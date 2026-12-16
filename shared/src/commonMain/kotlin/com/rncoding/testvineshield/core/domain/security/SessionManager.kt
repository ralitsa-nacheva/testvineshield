package com.rncoding.testvineshield.core.domain.security

import com.rncoding.testvineshield.core.domain.auth.SessionState
import com.rncoding.testvineshield.core.domain.datamodels.SessionDomainModel
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.repository.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serializes activity, expiry, unlock and logout writes. Unlock never extends absolute lifetime. */
class SessionManager(
    private val sessionRepository: SessionRepository,
    private val clock: AppClock,
    private val securitySettingsRepository: SecuritySettingsRepository
) {
    private val mutex = Mutex()
    private val permitIssuer = Any()
    private var permitGeneration = Any()

    /** Called with mutex held. Identity generations cannot wrap or revive an old permit. */
    private fun revokePermitsUnlocked() { permitGeneration = Any() }

    /** Read persisted authority, independent of the UI AuthState. No session refresh/activity write. */
    suspend fun issueOperationPermit(expectedUserId: Long): Result<SessionOperationPermit, AppError> = mutex.withLock {
        require(expectedUserId > 0)
        when (val checked = activeSessionUnlocked(expectedUserId)) {
            is Result.Error -> Result.Error(checked.error)
            is Result.Success -> Result.Success(SessionOperationPermit(
                permitIssuer, permitGeneration, checked.data.userId,
                checked.data.createdAt, checked.data.expiresAt
            ))
        }
    }

    /**
     * Validate before entering the operation and serialize it against session mutations.
     * Acquire this boundary BEFORE any database transaction. The block must be short and
     * must not call SessionManager, model calculation, networking, or user interaction.
     * Deadline/settings are checked at entry, not continuously during the block.
     * Callback failures/cancellation propagate; this boundary cannot undo completed writes.
     */
    suspend fun <T> withOperationPermit(
        permit: SessionOperationPermit,
        operation: suspend () -> T
    ): Result<T, AppError> = mutex.withLock {
        if (permit.issuer !== permitIssuer || permit.generation !== permitGeneration)
            return@withLock Result.Error(AuthError.NoActiveSession)
        val current = when (val checked = activeSessionUnlocked(permit.userId)) {
            is Result.Error -> return@withLock Result.Error(checked.error)
            is Result.Success -> checked.data
        }
        if (permit.generation !== permitGeneration || current.createdAt != permit.createdAt ||
            current.expiresAt != permit.expiresAt)
            return@withLock Result.Error(AuthError.NoActiveSession)
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        Result.Success(operation())
    }

    private suspend fun activeSessionUnlocked(expectedUserId: Long): Result<SessionDomainModel, AppError> {
        when (val state = stateUnlocked()) {
            is Result.Error -> return Result.Error(state.error)
            is Result.Success -> if (state.data != SessionState.Active)
                return Result.Error(AuthError.NoActiveSession)
        }
        val session = when (val read = sessionRepository.getSession()) {
            is Result.Error -> { revokePermitsUnlocked(); return Result.Error(read.error) }
            is Result.Success -> read.data
        }
        if (session == null) {
            revokePermitsUnlocked()
            return Result.Error(AuthError.NoActiveSession)
        }
        // Wrong-owner requests do not revoke another owner's valid permits.
        if (session.userId != expectedUserId) return Result.Error(AuthError.NoActiveSession)
        val now = clock.nowMillis()
        if (session.requiresUnlock || now < session.createdAt || now >= session.expiresAt) {
            revokePermitsUnlocked()
            return Result.Error(AuthError.NoActiveSession)
        }
        return Result.Success(session)
    }

    suspend fun createSession(userId: Long): Result<SessionDomainModel, AppError> = mutex.withLock {
        revokePermitsUnlocked()
        val now = clock.nowMillis()
        val session = SessionDomainModel(userId, now, now, now + SessionPolicy.MAX_SESSION_DURATION_MILLIS)
        when (val saved = sessionRepository.saveSession(session)) {
            is Result.Error -> Result.Error(saved.error)
            is Result.Success -> Result.Success(session)
        }
    }

    suspend fun getSession(): Result<SessionDomainModel?, AppError> = sessionRepository.getSession()

    suspend fun getSessionState(): Result<SessionState, AppError> = mutex.withLock { stateUnlocked() }

    private suspend fun stateUnlocked(): Result<SessionState, AppError> {
        val state = readStateUnlocked()
        if (state is Result.Error || (state is Result.Success && state.data != SessionState.Active))
            revokePermitsUnlocked()
        return state
    }

    private suspend fun readStateUnlocked(): Result<SessionState, AppError> {
        val session = when (val stored = sessionRepository.getSession()) {
            is Result.Error -> return Result.Error(stored.error)
            is Result.Success -> stored.data ?: return Result.Success(SessionState.LoggedOut)
        }
        val now = clock.nowMillis()
        if (now >= session.expiresAt) return when (val cleared = sessionRepository.clearSession()) {
            is Result.Error -> Result.Error(cleared.error)
            is Result.Success -> Result.Success(SessionState.Expired)
        }
        val settings = when (val saved = securitySettingsRepository.getSettings(session.userId)) {
            is Result.Error -> return Result.Error(saved.error)
            is Result.Success -> saved.data
        }
        if (!SecuritySettings.validTimeout(settings.inactivityTimeoutMillis))
            return Result.Error(SecurityError.InvalidLockSettings)
        return Result.Success(
            if (settings.inactivityLockEnabled && (now < session.lastActiveAt || now - session.lastActiveAt >= settings.inactivityTimeoutMillis))
                SessionState.TimedOut else SessionState.Active)
    }

    /** Call only after explicit successful authentication. */
    suspend fun refreshSession(expectedSession: SessionDomainModel? = null): Result<SessionDomainModel, AppError> = mutex.withLock {
        revokePermitsUnlocked()
        val session = when (val stored = sessionRepository.getSession()) {
            is Result.Error -> return@withLock Result.Error(stored.error)
            is Result.Success -> stored.data ?: return@withLock Result.Error(AuthError.NoActiveSession)
        }
        if (expectedSession != null && session != expectedSession)
            return@withLock Result.Error(AuthError.NoActiveSession)
        val now = clock.nowMillis()
        if (now >= session.expiresAt) return@withLock when (val cleared = sessionRepository.clearSession()) {
            is Result.Error -> Result.Error(cleared.error)
            is Result.Success -> Result.Error(AuthError.SessionExpired)
        }
        val refreshed = session.copy(lastActiveAt = now)
        when (val saved = sessionRepository.saveSession(refreshed)) {
            is Result.Error -> Result.Error(saved.error)
            is Result.Success -> Result.Success(refreshed)
        }
    }

    /** Genuine UI input only. An event after the deadline cannot unlock a session. */
    suspend fun recordActivity(at: Long): Result<Unit, AppError> = mutex.withLock {
        when (val state = stateUnlocked()) {
            is Result.Error -> return@withLock Result.Error(state.error)
            is Result.Success -> if (state.data != SessionState.Active)
                return@withLock Result.Error(AuthError.UnlockFailed)
        }
        val session = when (val stored = sessionRepository.getSession()) {
            is Result.Error -> return@withLock Result.Error(stored.error)
            is Result.Success -> stored.data ?: return@withLock Result.Error(AuthError.NoActiveSession)
        }
        val timestamp = minOf(at, clock.nowMillis())
        if (timestamp <= session.lastActiveAt) Result.Success(Unit)
        else sessionRepository.saveSession(session.copy(lastActiveAt = timestamp))
    }

    suspend fun clearSession(): Result<Unit, AppError> = mutex.withLock {
        revokePermitsUnlocked()
        sessionRepository.clearSession()
    }
}

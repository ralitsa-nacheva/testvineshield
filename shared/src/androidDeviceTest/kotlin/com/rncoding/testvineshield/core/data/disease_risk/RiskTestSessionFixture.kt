package com.rncoding.testvineshield.core.data.disease_risk

import com.rncoding.testvineshield.core.domain.datamodels.SessionDomainModel
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.repository.*
import com.rncoding.testvineshield.core.domain.security.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.flow.flowOf
import kotlinx.datetime.LocalDate

/** Explicit authenticated owner for Koin engine tests; no production authorization override. */
internal fun riskTestSessionManager(ownerId: Long): SessionManager {
    require(ownerId > 0)
    var stored: SessionDomainModel? = SessionDomainModel(ownerId, 1, 1, 1_000_000)
    val repository = object : SessionRepository {
        override suspend fun getSession(): Result<SessionDomainModel?, AppError> = Result.Success(stored)
        override suspend fun saveSession(session: SessionDomainModel): Result<Unit, AppError> { stored = session; return Result.Success(Unit) }
        override suspend fun clearSession(): Result<Unit, AppError> { stored = null; return Result.Success(Unit) }
    }
    val settings = object : SecuritySettingsRepository {
        override fun observeSettings(userId: Long) = flowOf(SecuritySettings())
        override suspend fun getSettings(userId: Long): Result<SecuritySettings, AppError> = Result.Success(SecuritySettings())
        override suspend fun saveSettings(userId: Long, settings: SecuritySettings): Result<Unit, AppError> = error("unused")
        override suspend fun setBiometricEnabled(userId: Long, enabled: Boolean): Result<Unit, AppError> = error("unused")
        override suspend fun setPinEnabled(userId: Long, enabled: Boolean): Result<Unit, AppError> = error("unused")
    }
    return SessionManager(repository, object : AppClock {
        override fun nowMillis() = 100L // Session time is separate from historical model calculation time.
        override fun today(timeZoneId: String) = LocalDate(2026, 12, 16)
    }, settings)
}

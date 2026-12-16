package com.rncoding.testvineshield.core.domain.security

import com.rncoding.testvineshield.core.domain.datamodels.SessionDomainModel
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.repository.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class SessionOperationPermitTest {
    private var now = 100L
    private var saved: SessionDomainModel? = SessionDomainModel(1,1,1,1_000_000)
    private var policy = SecuritySettings()
    private var readError: AppError? = null
    private var settingsError: AppError? = null
    private var clearError: AppError? = null
    private var saveError: AppError? = null
    private val storage = object : SessionRepository {
        override suspend fun getSession(): Result<SessionDomainModel?,AppError> = readError?.let { Result.Error(it) } ?: Result.Success(saved)
        override suspend fun saveSession(session:SessionDomainModel):Result<Unit,AppError> {
            saveError?.let { return Result.Error(it) };saved=session;return Result.Success(Unit)
        }
        override suspend fun clearSession():Result<Unit,AppError> {
            clearError?.let { return Result.Error(it) };saved=null;return Result.Success(Unit)
        }
    }
    private val settings = object : SecuritySettingsRepository {
        override fun observeSettings(userId:Long):Flow<SecuritySettings> = flowOf(policy)
        override suspend fun getSettings(userId:Long):Result<SecuritySettings,AppError> = settingsError?.let { Result.Error(it) } ?: Result.Success(policy)
        override suspend fun saveSettings(userId:Long,settings:SecuritySettings):Result<Unit,AppError> { policy=settings;return Result.Success(Unit) }
        override suspend fun setBiometricEnabled(userId:Long,enabled:Boolean):Result<Unit,AppError> = error("unused")
        override suspend fun setPinEnabled(userId:Long,enabled:Boolean):Result<Unit,AppError> = error("unused")
    }
    private val clock = object : AppClock { override fun nowMillis()=now; override fun today(timeZoneId:String)=kotlinx.datetime.LocalDate(2026,12,16) }
    private val manager = SessionManager(storage,clock,settings)
    private suspend fun permit()=assertIs<Result.Success<SessionOperationPermit>>(manager.issueOperationPermit(1)).data
    private suspend fun denied(ticket:SessionOperationPermit) {
        var ran=false
        assertIs<Result.Error<AppError>>(manager.withOperationPermit(ticket) { ran=true })
        assertFalse(ran)
    }
    @Test fun activePersistedSessionWorksWithoutUiAuthState()=runTest {
        val before=saved;val p=permit();assertEquals(1L,p.userId)
        assertEquals(42,assertIs<Result.Success<Int>>(manager.withOperationPermit(p) {42}).data)
        assertEquals(before,saved)
    }
    @Test fun wrongOwnerCannotIssueOrRevokeAnotherOwnerPermit()=runTest {
        val p=permit();assertIs<Result.Error<AppError>>(manager.issueOperationPermit(2))
        assertIs<Result.Success<Unit>>(manager.withOperationPermit(p) {})
    }
    @Test fun loggedOutCannotIssue()=runTest { saved=null;assertIs<Result.Error<AppError>>(manager.issueOperationPermit(1)) }
    @Test fun requiresUnlockCannotIssue()=runTest { saved=saved!!.copy(requiresUnlock=true);assertIs<Result.Error<AppError>>(manager.issueOperationPermit(1)) }
    @Test fun expiredPermitNeverRuns()=runTest { val p=permit();now=1_000_000;denied(p);assertNull(saved) }
    @Test fun inactivityDeadlineNeverRuns()=runTest { val p=permit();policy=policy.copy(inactivityLockEnabled=true,inactivityTimeoutMillis=60_000);now=60_001;denied(p) }
    @Test fun observedTimeoutCannotReviveAfterPolicyDisabled()=runTest {
        val p=permit();policy=policy.copy(inactivityLockEnabled=true,inactivityTimeoutMillis=60_000);now=60_001
        manager.getSessionState();policy=SecuritySettings();denied(p)
        assertIs<Result.Success<SessionOperationPermit>>(manager.issueOperationPermit(1))
    }
    @Test fun logoutRevokesEvenAfterSameTimestampRelogin()=runTest { val p=permit();manager.clearSession();now=1;manager.createSession(1);denied(p) }
    @Test fun replacementRevokesSameUserPermit()=runTest { val p=permit();manager.createSession(1);denied(p) }
    @Test fun explicitRefreshRevokesOldPermit()=runTest { val p=permit();manager.refreshSession();denied(p);permit() }
    @Test fun activityDoesNotInvalidatePermitOrExtendAbsoluteExpiry()=runTest { val p=permit();manager.recordActivity(now);assertIs<Result.Success<Unit>>(manager.withOperationPermit(p) {});assertEquals(1_000_000L,saved!!.expiresAt) }
    @Test fun foreignIssuerNeverRuns()=runTest { val p=permit();var ran=false;val other=SessionManager(storage,clock,settings);assertIs<Result.Error<AppError>>(other.withOperationPermit(p) {ran=true});assertFalse(ran) }
    @Test fun settingsFailurePreservesTypedErrorAndRevokes()=runTest {
        val p=permit();val e=UnexpectedError();settingsError=e
        assertSame(e,assertIs<Result.Error<AppError>>(manager.withOperationPermit(p) {error("not called")}).error)
        settingsError=null;denied(p)
    }
    @Test fun sessionReadFailurePreservesTypedError()=runTest { val p=permit();val e=UnexpectedError();readError=e;assertSame(e,assertIs<Result.Error<AppError>>(manager.withOperationPermit(p) {}).error) }
    @Test fun invalidSettingsFailClosed()=runTest { val p=permit();policy=policy.copy(inactivityTimeoutMillis=0);denied(p) }
    @Test fun clockBeforeSessionCreationIsRejected()=runTest { val p=permit();now=0;denied(p) }
    @Test fun failedLogoutStillRevokesPreviouslyIssuedPermit()=runTest { val p=permit();clearError=UnexpectedError();assertIs<Result.Error<AppError>>(manager.clearSession());assertNotNull(saved);denied(p) }
    @Test fun failedReplacementDoesNotReviveOldPermit()=runTest { val p=permit();saveError=UnexpectedError();manager.createSession(1);denied(p) }
    @Test fun callbackExceptionPropagatesAndReleasesMutex()=runTest {
        val p=permit();val e=IllegalStateException("controlled")
        assertSame(e,assertFailsWith<IllegalStateException> {manager.withOperationPermit(p) {throw e}})
        manager.clearSession();assertNull(saved)
    }
    @Test fun cancellationPropagatesAndReleasesMutex()=runTest {
        val p=permit();assertFailsWith<CancellationException> {manager.withOperationPermit(p) {throw CancellationException("controlled")}}
        manager.clearSession();assertNull(saved)
    }
    @Test fun logoutWaitsForEnteredOperationThenRevokesPermit()=runTest {
        val p=permit();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val operation=async {manager.withOperationPermit(p) {entered.complete(Unit);release.await();7}}
        entered.await();val logout=async {manager.clearSession()};yield();assertFalse(logout.isCompleted)
        release.complete(Unit);assertEquals(7,assertIs<Result.Success<Int>>(operation.await()).data)
        assertIs<Result.Success<Unit>>(logout.await());denied(p)
    }
    @Test fun cancelledWaiterCannotRunAfterLockIsReleased()=runTest {
        val p=permit();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val first=launch {manager.withOperationPermit(p) {entered.complete(Unit);release.await()}}
        entered.await();var ran=false;val waiter=launch {manager.withOperationPermit(p) {ran=true}}
        yield();waiter.cancelAndJoin();release.complete(Unit);first.join();assertFalse(ran)
        manager.clearSession()
    }
    @Test fun permitsCanGuardMoreThanOneShortOperationUntilRevoked()=runTest {
        val p=permit();repeat(2) {assertIs<Result.Success<Unit>>(manager.withOperationPermit(p) {})}
    }
    @Test fun sessionUnlockFlagChangedAfterIssueDenies()=runTest {val p=permit();saved=saved!!.copy(requiresUnlock=true);denied(p)}
    @Test fun changedSessionIdentityInStorageDenies()=runTest {val p=permit();saved=saved!!.copy(createdAt=2);denied(p)}
    @Test fun legacyDefaultOffStillIgnoresInactivity()=runTest {now=900_000;assertEquals(com.rncoding.testvineshield.core.domain.auth.SessionState.Active,assertIs<Result.Success<*>>(manager.getSessionState()).data)}
    @Test fun legacyLateActivityCannotUnlock()=runTest {policy=policy.copy(inactivityLockEnabled=true,inactivityTimeoutMillis=60_000);now=60_001;assertIs<Result.Error<AppError>>(manager.recordActivity(now));assertEquals(1L,saved!!.lastActiveAt)}
    @Test fun legacyRefreshCannotExtendAbsoluteExpiry()=runTest {val s=assertIs<Result.Success<SessionDomainModel>>(manager.refreshSession()).data;assertEquals(1_000_000L,s.expiresAt);assertEquals(now,s.lastActiveAt)}
    @Test fun legacyRefreshRejectsChangedExpectedSession()=runTest {val old=saved!!;saved=old.copy(createdAt=2);assertIs<Result.Error<AppError>>(manager.refreshSession(old));assertEquals(1L,saved!!.lastActiveAt)}
    @Test fun legacyOldActivityCannotRestoreClearedSession()=runTest {manager.clearSession();assertIs<Result.Error<AppError>>(manager.recordActivity(now));assertNull(saved)}

    @Test fun observedUnlockFlagCannotReviveOldPermit()=runTest {val p=permit();saved=saved!!.copy(requiresUnlock=true);denied(p);saved=saved!!.copy(requiresUnlock=false);denied(p)}
    @Test fun wrongOwnerCannotUseCapturedPermitAfterSessionReplacement()=runTest {val p=permit();manager.createSession(2);denied(p)}

}

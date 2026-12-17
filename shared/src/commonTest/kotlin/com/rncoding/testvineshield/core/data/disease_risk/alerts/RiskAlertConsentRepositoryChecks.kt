package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.sqlite.*
import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.*
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.datamodels.SessionDomainModel
import com.rncoding.testvineshield.core.domain.repository.*
import com.rncoding.testvineshield.core.domain.security.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.datetime.LocalDate
import kotlin.test.*

/** Real SQL/SessionManager boundary. Platform wrappers own drivers; no common host JNI initializer. */
internal class RiskAlertConsentRepositoryChecks(private val driver:SQLiteDriver,private val path:String) {
    private var now=100L;private var stored:SessionDomainModel?=SessionDomainModel(1,1,1,1_000_000)
    private var active=false;private var reads=0;private var writes=0
    private var beforeWrite:(suspend()->Unit)?=null
    private val clock=object:AppClock {override fun nowMillis()=now;override fun today(timeZoneId:String)=LocalDate(2026,12,17)}
    private val sessionRepo=object:SessionRepository {
        override suspend fun getSession():Result<SessionDomainModel?,AppError> {check(!active);return Result.Success(stored)}
        override suspend fun saveSession(session:SessionDomainModel):Result<Unit,AppError> {check(!active);stored=session;return Result.Success(Unit)}
        override suspend fun clearSession():Result<Unit,AppError> {check(!active);stored=null;return Result.Success(Unit)}
    }
    private val settings=object:SecuritySettingsRepository {
        override fun observeSettings(userId:Long)=flowOf(SecuritySettings())
        override suspend fun getSettings(userId:Long):Result<SecuritySettings,AppError> {check(!active);return Result.Success(SecuritySettings())}
        override suspend fun saveSettings(userId:Long,settings:SecuritySettings):Result<Unit,AppError> = error("unused")
        override suspend fun setBiometricEnabled(userId:Long,enabled:Boolean):Result<Unit,AppError> = error("unused")
        override suspend fun setPinEnabled(userId:Long,enabled:Boolean):Result<Unit,AppError> = error("unused")
    }
    private val sessions=SessionManager(sessionRepo,clock,settings)
    private var version="model-v1"
    private val type=DiseaseRiskModelType.DOWNY_MILDEW_SECONDARY
    private val model=object:DiseaseRiskModel {
        override val modelType=type;override val modelVersion get()=version
        override fun evaluate(input:DiseaseRiskInput,previousState:DiseaseRiskModelState?,calculatedAt:Long):DiseaseRiskModelEvaluation=error("Must never evaluate during consent")
    }
    private val registry=DiseaseRiskModelRegistry(listOf(model))
    private val tx=object:RiskSnapshotTransactions {
        private suspend fun <T> run(write:Boolean,block:suspend(RiskAlertJournalSql)->T):T {
            if(write) {writes++;beforeWrite?.invoke()} else reads++
            return driver.open(path).use {c ->
                c.execSQL("PRAGMA foreign_keys=ON");c.execSQL("PRAGMA recursive_triggers=ON");c.execSQL("BEGIN ${if(write) "IMMEDIATE" else "DEFERRED"}");active=true
                try {
                    val sql=object:RiskAlertJournalSql {override suspend fun <R> statement(sql:String,block:(SQLiteStatement)->R):R=c.prepare(sql).use(block)}
                    val value=block(sql);currentCoroutineContext().ensureActive();c.execSQL("COMMIT");value
                } catch(e:Throwable) {c.execSQL("ROLLBACK");throw e} finally {active=false}
            }
        }
        override suspend fun <T> read(block:suspend(RiskAlertJournalSql)->T)=run(false,block)
        override suspend fun <T> write(block:suspend(RiskAlertJournalSql)->T)=run(true,block)
    }
    private fun repository()=RiskAlertConsentRepositoryImpl(tx,sessions,registry,clock,RiskAlertConsentRecipeReconcilerImpl(tx,registry,clock))
    private val repo=repository()
    fun initialize() {RiskAlertConsentChecks(driver,path).initialize()}
    private fun mutate(sql:String)=driver.open(path).use {it.execSQL(sql)}
    private fun count(table:String)=driver.open(path).use {c ->c.prepare("SELECT count(*) FROM $table").use {check(it.step());it.getLong(0)}}
    private suspend fun prepare(r:RiskAlertConsentRepository=repo)=assertNotNull(assertIs<Result.Success<PreparedRiskAlertConsent?>>(r.prepare(1,2,3,4,type)).data)
    private suspend fun decide(ticket:PreparedRiskAlertConsent,enabled:Boolean=true,r:RiskAlertConsentRepository=repo)=assertIs<Result.Success<RiskAlertConsentChange>>(r.decide(ticket,enabled)).data
    suspend fun defaultOffPreparationDoesNotCreateDecision() {val t=prepare();assertFalse(t.snapshot.granted);assertEquals(0L,t.snapshot.revision);assertEquals("model-v1",t.scope.modelVersion);assertEquals(1,writes);assertEquals(0L,count("risk_alert_consent"))}
    suspend fun grantAndRevokeUseTrustedActorAndTime() {assertEquals(RiskAlertConsentChange.APPLIED,decide(prepare()));now=200;assertEquals(RiskAlertConsentChange.APPLIED,decide(prepare(),false));val t=prepare();assertFalse(t.snapshot.effective);assertEquals(1L,t.snapshot.updatedBy);assertEquals(200L,t.snapshot.updatedAt);assertEquals(2L,count("risk_alert_consent_audit"))}
    suspend fun missingSessionCannotAcquireReader() {stored=null;assertIs<Result.Error<*>>(repo.prepare(1,2,3,4,type));assertEquals(0,reads)}
    suspend fun wrongAccountCannotAcquireReader() {stored=SessionDomainModel(9,1,1,1_000_000);assertIs<Result.Error<*>>(repo.prepare(1,2,3,4,type));assertEquals(0,reads)}
    suspend fun unavailableScopeReturnsNoConfirmation() {val result=repo.prepare(1,999,3,4,type);assertNull(assertIs<Result.Success<PreparedRiskAlertConsent?>>(result).data);assertEquals(0L,count("risk_alert_consent"))}
    suspend fun unregisteredModelHasNoConfirmation() {assertNull(assertIs<Result.Success<PreparedRiskAlertConsent?>>(repo.prepare(1,2,3,4,DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS)).data)}
    suspend fun consumedConfirmationCannotWriteTwice() {val t=prepare();assertEquals(RiskAlertConsentChange.APPLIED,decide(t));assertEquals(RiskAlertConsentChange.EXPIRED,decide(t));assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun foreignRepositoryCannotUseConfirmation() {val t=prepare();assertEquals(RiskAlertConsentChange.EXPIRED,decide(t,r=repository()));assertEquals(1,writes);assertEquals(RiskAlertConsentChange.APPLIED,decide(t))}
    suspend fun fabricatedConfirmationCannotWrite() {val real=prepare();val fake=object:PreparedRiskAlertConsent(){override val scope=real.scope;override val snapshot=real.snapshot};assertEquals(RiskAlertConsentChange.EXPIRED,decide(fake));assertEquals(1,writes)}
    suspend fun logoutInvalidatesOriginalConfirmation() {val t=prepare();sessions.clearSession();assertIs<Result.Error<*>>(repo.decide(t,true));assertEquals(1,writes)}
    suspend fun sameAccountNewLoginCannotReviveConfirmation() {val t=prepare();sessions.clearSession();sessions.createSession(1);assertIs<Result.Error<*>>(repo.decide(t,true));assertEquals(1,writes)}
    suspend fun lifetimeExpiryDoesNotAcquireWriter() {val t=prepare();now+=60_000;assertEquals(RiskAlertConsentChange.EXPIRED,decide(t));assertEquals(1,writes)}
    suspend fun clockRollbackDoesNotAcquireWriter() {val t=prepare();now--;assertEquals(RiskAlertConsentChange.EXPIRED,decide(t));assertEquals(1,writes)}
    suspend fun modelChangeRequiresFreshConfirmation() {val t=prepare();version="model-v2";assertEquals(RiskAlertConsentChange.STALE,decide(t));assertEquals(0L,count("risk_alert_consent"))}
    suspend fun configurationChangeRequiresFreshConfirmation() {val t=prepare();mutate("UPDATE disease_risk_monitoring_configuration SET monitoring_start_date='2026-12-02'");assertEquals(RiskAlertConsentChange.STALE,decide(t));assertEquals(0L,count("risk_alert_consent_audit"))}
    suspend fun competingConfirmationsCannotOverwrite() {val first=prepare();val second=prepare();assertEquals(RiskAlertConsentChange.APPLIED,decide(first));assertEquals(RiskAlertConsentChange.STALE,decide(second,false));assertTrue(prepare().snapshot.effective);assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun unchangedChoiceDoesNotAddAudit() {decide(prepare());assertEquals(RiskAlertConsentChange.UNCHANGED,decide(prepare()));assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun ownershipTransferRejectsPendingDecision() {val t=prepare();mutate("UPDATE vineyard SET user_id=9");assertEquals(RiskAlertConsentChange.STALE,decide(t));assertEquals(0L,count("risk_alert_consent"))}
    suspend fun auditFailureRollsBackAndConsumesConfirmation() {val t=prepare();mutate("CREATE TRIGGER reject_audit BEFORE INSERT ON risk_alert_consent_audit BEGIN SELECT RAISE(ABORT,'controlled'); END");assertIs<Result.Error<*>>(repo.decide(t,true));assertEquals(0L,count("risk_alert_consent"));assertEquals(RiskAlertConsentChange.EXPIRED,decide(t))}
    suspend fun cancellationIsNotConvertedToDatabaseError() {val t=prepare();beforeWrite={throw CancellationException("controlled")};assertFailsWith<CancellationException> {repo.decide(t,true)};assertEquals(0L,count("risk_alert_consent"));assertEquals(RiskAlertConsentChange.EXPIRED,decide(t))}
    suspend fun writerWaitCannotExtendConfirmationLifetime() {val t=prepare();beforeWrite={now+=60_000};assertEquals(RiskAlertConsentChange.EXPIRED,decide(t));assertEquals(0L,count("risk_alert_consent"))}
    suspend fun appLockDeniesPendingDecisionBeforeWriter() {val t=prepare();stored=stored!!.copy(requiresUnlock=true);assertIs<Result.Error<*>>(repo.decide(t,true));assertEquals(1,writes)}
    suspend fun absoluteSessionExpiryDeniesBeforeWriter() {val t=prepare();now=1_000_001;assertIs<Result.Error<*>>(repo.decide(t,true));assertEquals(1,writes)}
    suspend fun concurrentUseOfOneConfirmationProducesOneAudit() {val t=prepare();val outcomes=coroutineScope {listOf(async {decide(t)},async {decide(t)}).awaitAll()};assertEquals(setOf(RiskAlertConsentChange.APPLIED,RiskAlertConsentChange.EXPIRED),outcomes.toSet());assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun locationChangeRejectsPendingFirstGrant() {val t=prepare();mutate("UPDATE vineyard SET latitude=43");assertEquals(RiskAlertConsentChange.STALE,decide(t));assertEquals(0L,count("risk_alert_consent"))}
    suspend fun catalogueChangeRejectsPendingFirstGrant() {val t=prepare();mutate("UPDATE disease SET code='different'");assertEquals(RiskAlertConsentChange.STALE,decide(t));assertEquals(0L,count("risk_alert_consent"))}
    suspend fun writerWaitCannotExtendAbsoluteSessionLifetime() {stored=stored!!.copy(expiresAt=200);val t=prepare();beforeWrite={now=200};assertEquals(RiskAlertConsentChange.EXPIRED,decide(t));assertEquals(0L,count("risk_alert_consent"))}
    suspend fun changedModelRevokesBeforeReturningPreparation() {decide(prepare());version="model-v2";val current=prepare();assertFalse(current.snapshot.granted);assertEquals(2L,current.snapshot.revision);assertNull(current.snapshot.updatedBy);version="model-v1";assertFalse(prepare().snapshot.effective);assertEquals(2L,count("risk_alert_consent_audit"))}
    suspend fun pendingDecisionCannotHideRegistryRevocation() {decide(prepare());val old=prepare();version="model-v2";assertEquals(RiskAlertConsentChange.STALE,decide(old));version="model-v1";assertFalse(prepare().snapshot.granted);assertEquals(2L,count("risk_alert_consent_audit"))}
    suspend fun freshExplicitDecisionCanGrantAfterRecipeRevocation() {decide(prepare());version="model-v2";val current=prepare();assertFalse(current.snapshot.effective);assertEquals(RiskAlertConsentChange.APPLIED,decide(current));val after=prepare();assertTrue(after.snapshot.effective);assertEquals(3L,after.snapshot.revision);assertEquals(1L,after.snapshot.updatedBy);assertEquals(3L,count("risk_alert_consent_audit"))}
}

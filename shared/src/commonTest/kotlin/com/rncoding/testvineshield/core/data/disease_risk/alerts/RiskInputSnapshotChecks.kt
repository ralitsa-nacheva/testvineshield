package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.datamodels.SessionDomainModel
import com.rncoding.testvineshield.core.domain.security.SessionManager
import com.rncoding.testvineshield.core.domain.security.SecuritySettings
import com.rncoding.testvineshield.core.domain.repository.SessionRepository
import com.rncoding.testvineshield.core.domain.repository.SecuritySettingsRepository
import com.rncoding.testvineshield.core.domain.time.AppClock
import com.rncoding.testvineshield.core.domain.error.AppError
import com.rncoding.testvineshield.core.domain.error.Result as AppResult
import androidx.sqlite.*
import com.rncoding.testvineshield.core.data.backup.*
import com.rncoding.testvineshield.core.data.disease_risk.DiseaseRiskStateCodec
import com.rncoding.testvineshield.core.domain.disease_risk.*
import kotlinx.coroutines.*
import kotlin.test.*

/** No @Test/native initializer: wrappers own disposable SQLite/Sealite files. Not generated Room. */
internal class RiskInputSnapshotChecks(private val driver:SQLiteDriver,private val path:String,private val digest:RiskAlertSha256) {
    private var active:RiskAlertJournalSql?=null
    private var readerLeases=0
    private var boundFailureAfter:String?=null
    private var boundCancelAfter:String?=null
    private var afterReadersRelease:(()->Unit)?=null
    private var throwFromModel=false
    private var modelCalls=0
    private var interruptedUpdates=0
    private var failInterruptedAt:Int?=null
    private var cancelInterrupted=false
    private var factoryCalls=0
    private var partial=false
    private var forcedInput:DiseaseRiskInputResult?=null
    private var forcedState:DiseaseRiskPersistence.StateLoadResult?=null
    private var type=DiseaseRiskModelType.DOWNY_MILDEW_SECONDARY
    private var version="DOWNY_SECONDARY_GROWCARE_V5"
    private val model=object : DiseaseRiskModel {
        override val modelType get()=type;override val modelVersion get()=version
        override fun evaluate(input:DiseaseRiskInput,previousState:DiseaseRiskModelState?,calculatedAt:Long):DiseaseRiskModelEvaluation {
            modelCalls++;if(throwFromModel)error("controlled model failure");return evaluation()
        }
    }
    private val tx=object : RiskSnapshotTransactions {
        private suspend fun <T> run(write:Boolean,block:suspend(RiskAlertJournalSql)->T):T = driver.open(path).use { c ->
            if(write)check(readerLeases==0) {"Writer acquired inside capture reader"} else readerLeases++
            c.execSQL("BEGIN ${if(write) "IMMEDIATE" else "DEFERRED"}")
            val sql=object : RiskAlertJournalSql { override suspend fun <R> statement(sql:String,block:(SQLiteStatement)->R):R=c.prepare(sql).use(block).also {
                if(sql.startsWith("UPDATE risk_alert_attempt SET revision=2,outcome='INTERRUPTED'")) {
                    interruptedUpdates++
                    if(interruptedUpdates==failInterruptedAt) {
                        if(cancelInterrupted)throw CancellationException("controlled interrupted bookkeeping cancellation")
                        error("controlled interrupted bookkeeping failure")
                    }
                }
                if(boundCancelAfter!=null && sql.startsWith(boundCancelAfter!!))throw CancellationException("controlled gap cancellation")
                if(boundFailureAfter!=null && sql.startsWith(boundFailureAfter!!))error("controlled bound completion failure")
            } }
            active=sql
            try { val value=block(sql);currentCoroutineContext().ensureActive();c.execSQL("COMMIT");value }
            catch(error:Throwable) { try { c.execSQL("ROLLBACK") } catch(rollback:Throwable) { if(rollback!==error) error.addSuppressed(rollback) };throw error }
            finally { active=null;if(!write)readerLeases-- }
        }
        override suspend fun <T> read(block:suspend(RiskAlertJournalSql)->T):T=run(false,block).also {if(readerLeases==0)afterReadersRelease?.let {action ->afterReadersRelease=null;action()}}
        override suspend fun <T> write(block:suspend(RiskAlertJournalSql)->T):T=run(true,block)
    }
    private val persistence=object : DiseaseRiskPersistence {
        override suspend fun loadState(vineyardId:Long,blockId:Long,diseaseId:Long,model:DiseaseRiskModel):DiseaseRiskPersistence.StateLoadResult {
            check(active!=null);return forcedState ?: DiseaseRiskPersistence.StateLoadResult.NotFound
        }
        override suspend fun saveEvaluation(evaluation:DiseaseRiskModelEvaluation) { error("Separate persistence save must not run") }
    }
    private val factory=object : DiseaseRiskInputFactory {
        override suspend fun createInput(modelType:DiseaseRiskModelType,diseaseId:Long,vineyardId:Long,blockId:Long,calculatedAt:Long,previousState:DiseaseRiskModelState?):DiseaseRiskInputResult {
            factoryCalls++;val sql=checkNotNull(active)
            val forced=forcedInput
            if(forced is DiseaseRiskInputResult.MonitoringDisabled || forced is DiseaseRiskInputResult.MissingMonitoringConfiguration || forced==DiseaseRiskInputResult.NoNewWeather)return requireNotNull(forced)
            val tracedEnd=minOf(86_400_000L,(calculatedAt/3_600_000L)*3_600_000L)
            if(tracedEnd>0)currentCoroutineContext()[RiskInputWindowTrace]?.record(0,tracedEnd)
            if(forced!=null)return forced
            if(partial) return DiseaseRiskInputResult.InsufficientWeather("controlled missing evidence")
            val points=sql.statement("SELECT timestamp,temperature_2m FROM weather_history WHERE vineyard_id=2 ORDER BY timestamp") { s -> buildList {
                while(s.step()) add(DiseaseRiskWeatherPoint(s.getLong(0),s.getDouble(1),80.0,10.0,0.0,0.2,0.2,null,false))
            } }
            return DiseaseRiskInputResult.Success(DiseaseRiskInput(diseaseId,vineyardId,blockId,"UTC",points,emptyList(),DiseaseRiskHostContext(null,null,emptyList()),kotlinx.datetime.LocalDate(1970,1,1)))
        }
    }
    private fun store(transactions:RiskSnapshotTransactions=tx)=RoomDiseaseRiskInputSnapshots(transactions,factory,persistence,DiseaseRiskStateCodec())
    fun initialize() = driver.open(path).use { c ->
        c.execSQL("PRAGMA journal_mode=WAL")
        for(spec in BackupTablePolicy.tables) {
            val fields=BackupImportFields.tables.getValue(spec.name)
            val cols=spec.columns.joinToString(",") { name ->
                val t=fields.getValue(name).removeSuffix("?");"\"$name\" "+when(t) { "Double" -> "REAL";"Long","Int","Boolean" -> "INTEGER";else -> "TEXT" }
            }
            val pk=spec.primaryKey.joinToString(",") { "\"$it\"" }
            c.execSQL("CREATE TABLE \"${spec.name}\" ($cols,PRIMARY KEY($pk))")
        }
        c.execSQL("CREATE TABLE user(user_id INTEGER PRIMARY KEY)")
        c.execSQL("INSERT INTO user VALUES(1),(9)")
        (RiskAlertJournalSchema.statements+RiskAlertConsentSchema.statements+RiskAlertConsentRevocationSchema.statements+(RiskAlertAttemptSchema.statements+RiskInputFailureSchema.statements)).forEach(c::execSQL)
        c.execSQL("INSERT INTO vineyard(vineyard_id,user_id,latitude,longitude,time_zone) VALUES(2,1,42,23,'UTC'),(20,9,40,22,'UTC')")
        c.execSQL("INSERT INTO block(block_id,vineyard_id) VALUES(3,2)")
        c.execSQL("INSERT INTO disease(disease_id,is_predefined,code) VALUES(4,1,'GRAPE_DOWNY_MILDEW')")
        c.execSQL("INSERT INTO weather_source VALUES(2,'generation-1')")
        c.execSQL("INSERT INTO disease_risk_monitoring_configuration VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','1970-01-01',1)")
        for(i in 0..23) {
            c.execSQL("INSERT INTO weather_history(weather_id,vineyard_id,timestamp,temperature_2m,is_day) VALUES(${i+1},2,${i*3_600_000L},20,0)")
            c.execSQL("INSERT INTO weather_history_source VALUES(${i+1},'generation-1',100,42,23,'UTC')")
        }
    }
    private fun mutate(sql:String)=driver.open(path).use { it.execSQL(sql) }
    private fun count()=driver.open(path).use { c -> c.prepare("SELECT count(*) FROM disease_risk_evaluation").use { check(it.step());it.getLong(0) } }
    private suspend fun capture(s:DiseaseRiskInputSnapshots)=s.capture(model,2,3,4,86_400_001)
    private fun evaluation()=DiseaseRiskModelEvaluation(DiseaseRiskResult(4,2,3,86_400_001,type,version,
        DiseaseRiskEvaluationStatus.CALCULATED,DiseaseRiskLevel.HIGH,DiseaseRiskConfidence.MODERATE,DiseaseRiskEvent.SECONDARY_INFECTION_CONDITIONS,2.0,emptyList()),null)
    suspend fun unchangedInputCommitsViaRealWriter() { val s=store();assertTrue(s.commit(capture(s),evaluation()));assertEquals(1L,count()) }
    private suspend fun stale(change:String) { val s=store();val t=capture(s);mutate(change);assertFalse(s.commit(t,evaluation()));assertEquals(0L,count()) }
    suspend fun amendedWeatherRejectsStaleResult()=stale("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")
    suspend fun changedGenerationRejectsEvenIdenticalWeather()=stale("UPDATE weather_source SET generation='generation-2'")
    suspend fun disabledConfigurationRejectsStaleResult()=stale("UPDATE disease_risk_monitoring_configuration SET enabled=0")
    suspend fun changedStateRejectsStaleResult()=stale("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','x','{}',99)")
    suspend fun insertedOccurrenceRejectsStaleResult()=stale("INSERT INTO disease_occurrence(occurrence_id,vineyard_id,block_id,disease_id,status,observed_at,severity) VALUES(7,2,3,4,'active','1970-01-01',50)")
    suspend fun newStageObservationRejectsStaleResult()=stale("INSERT INTO block_stage_observation VALUES(3,'1970-01-01','flowering')")
    suspend fun changedOwnerRejectsStaleResult()=stale("UPDATE vineyard SET user_id=8 WHERE vineyard_id=2")
    suspend fun deletedBlockRejectsStaleResult()=stale("DELETE FROM block WHERE block_id=3")
    suspend fun unrelatedOwnerChangeDoesNotReject() { val s=store();val t=capture(s);mutate("UPDATE vineyard SET latitude=41 WHERE vineyard_id=20");assertTrue(s.commit(t,evaluation())) }
    suspend fun consumedTicketCannotWriteTwice() { val s=store();val t=capture(s);assertTrue(s.commit(t,evaluation()));assertFalse(s.commit(t,evaluation()));assertEquals(1L,count()) }
    suspend fun foreignIssuerCannotUseTicket() { val a=store();val t=capture(a);assertFalse(store().commit(t,evaluation()));assertTrue(a.commit(t,evaluation())) }
    suspend fun wrongEvaluationScopeCannotBeCommitted() { val s=store();val t=capture(s);assertFailsWith<IllegalArgumentException> { s.commit(t,evaluation().copy(result=evaluation().result.copy(blockId=88))) };assertEquals(0L,count()) }
    suspend fun partialInputRemainsTypedAndCannotCommit() { partial=true;val s=store();val t=capture(s);assertIs<DiseaseRiskInputResult.InsufficientWeather>(t.inputResult);assertFalse(s.commit(t,evaluation()));assertEquals(0L,count()) }
    suspend fun missingScopeStopsBeforeFactory() { mutate("DELETE FROM block WHERE block_id=3");assertFails { capture(store()) };assertEquals(0,factoryCalls) }
    suspend fun callerCannotMutateRetainedWeatherList() { val s=store();val t=capture(s);val a=assertIs<DiseaseRiskInputResult.Success>(t.inputResult);(a.input.hourlyWeather as MutableList).clear();assertEquals(24,assertIs<DiseaseRiskInputResult.Success>(t.inputResult).input.hourlyWeather.size);assertTrue(s.commit(t,evaluation())) }
    suspend fun privateDiseaseOtherWorkspaceIsRejected() { mutate("INSERT INTO workspace VALUES(8,9)");mutate("UPDATE disease SET is_predefined=0,workspace_id=8");assertFails { capture(store()) };assertEquals(0,factoryCalls) }
    suspend fun oversizedStateFailsBeforeDaoMaterialization() { mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','x',printf('%.*c',1048577,'x'),99)");assertFails { capture(store()) };assertEquals(0,factoryCalls) }
    suspend fun malformedUtf8FailsBeforeFactory() { mutate("UPDATE vineyard SET time_zone=CAST(X'FF' AS TEXT) WHERE vineyard_id=2");assertFails { capture(store()) };assertEquals(0,factoryCalls) }
    suspend fun malformedUtf8AmendmentCannotCollapseDuringCommit()=stale("UPDATE vineyard SET time_zone=CAST(X'FE' AS TEXT) WHERE vineyard_id=2")
    suspend fun concurrentUseOfOneTicketCommitsOnlyOnce() = coroutineScope {
        val s=store();val t=capture(s)
        val outcomes=listOf(async(Dispatchers.IO) { s.commit(t,evaluation()) },async(Dispatchers.IO) { s.commit(t,evaluation()) }).awaitAll()
        assertEquals(1,outcomes.count { it });assertEquals(1L,count())
    }
    suspend fun cancellationBeforeCommitRollsBackAndConsumesTicket() {
        val boundary=object : RiskSnapshotTransactions {
            override suspend fun <T> read(block:suspend(RiskAlertJournalSql)->T):T=tx.read(block)
            override suspend fun <T> write(block:suspend(RiskAlertJournalSql)->T):T=tx.write { sql ->
                block(sql);throw CancellationException("controlled cancellation after evaluation insert")
            }
        }
        val s=store(boundary);val ticket=capture(s)
        assertFailsWith<CancellationException> { s.commit(ticket,evaluation()) }
        assertEquals(0L,count());assertFalse(s.commit(ticket,evaluation()))
    }
    private var sessionRecord: SessionDomainModel? =
        SessionDomainModel(1,1,1,1_000_000)
    private fun sessionManager(): SessionManager {
        val storage=object : SessionRepository {
            override suspend fun getSession():AppResult<SessionDomainModel?,AppError> = AppResult.Success(sessionRecord)
            override suspend fun saveSession(session:SessionDomainModel):AppResult<Unit,AppError> {sessionRecord=session;return AppResult.Success(Unit)}
            override suspend fun clearSession():AppResult<Unit,AppError> {sessionRecord=null;return AppResult.Success(Unit)}
        }
        val settings=object : SecuritySettingsRepository {
            override fun observeSettings(userId:Long)=kotlinx.coroutines.flow.flowOf(SecuritySettings())
            override suspend fun getSettings(userId:Long):AppResult<SecuritySettings,AppError> = AppResult.Success(SecuritySettings())
            override suspend fun saveSettings(userId:Long,settings:SecuritySettings):AppResult<Unit,AppError> = error("unused")
            override suspend fun setBiometricEnabled(userId:Long,enabled:Boolean):AppResult<Unit,AppError> = error("unused")
            override suspend fun setPinEnabled(userId:Long,enabled:Boolean):AppResult<Unit,AppError> = error("unused")
        }
        return SessionManager(storage,object : AppClock {
            override fun nowMillis()=100L
            override fun today(timeZoneId:String)=kotlinx.datetime.LocalDate(2026,12,16)
        },settings)
    }
    private var automationNow=86_400_010L
    private val automationClock=object:AppClock {
        override fun nowMillis()=automationNow
        override fun today(timeZoneId:String)=kotlinx.datetime.LocalDate(1970,1,2)
    }
    private val startupAttempts by lazy {RoomRiskAlertAttemptStartupReconciler(tx,automationClock)}
    private fun bound(sessions:SessionManager)=SessionBoundDiseaseRiskInputSnapshots(tx,store(),sessions,DiseaseRiskModelRegistry(listOf(model)),automationClock,digest,startupAttempts)
    suspend fun activeSessionOwnerCommitsActualWriter() {val sessions=sessionManager();val s=bound(sessions);assertTrue(s.commit(capture(s),evaluation()));assertEquals(1L,count())}
    suspend fun logoutAfterCapturePreventsActualWriter() {val sessions=sessionManager();val s=bound(sessions);val t=capture(s);sessions.clearSession();assertFalse(s.commit(t,evaluation()));assertEquals(0L,count())}
    suspend fun reloginSameAccountDoesNotReviveCapturedRisk() {val sessions=sessionManager();val s=bound(sessions);val t=capture(s);sessions.clearSession();sessions.createSession(1);assertFalse(s.commit(t,evaluation()));assertEquals(0L,count())}
    suspend fun loggedOutCaptureStopsBeforeFactory() {sessionRecord=null;val s=bound(sessionManager());assertFails {capture(s)};assertEquals(0,factoryCalls);assertEquals(0L,count())}
    suspend fun wrongSessionOwnerStopsBeforeFactory() {sessionRecord=sessionRecord!!.copy(userId=9);val s=bound(sessionManager());assertFails {capture(s)};assertEquals(0,factoryCalls);assertEquals(0L,count())}
    suspend fun genuineActivityRetainsCapturedRiskAuthority() {val sessions=sessionManager();val s=bound(sessions);val t=capture(s);sessions.recordActivity(100);assertTrue(s.commit(t,evaluation()));assertEquals(1L,count())}

    suspend fun inheritedOriginalPermitCommitsActualWriter() {
        val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data
        val service=bound(sessions)
        val ticket=withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)) {capture(service)}
        assertTrue(service.commit(ticket,evaluation()));assertEquals(1L,count())
    }
    suspend fun inheritedRevokedPermitCannotAcquireFreshAuthority() {
        val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data
        sessions.clearSession();sessions.createSession(1)
        val service=bound(sessions)
        assertFails {withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)) {capture(service)}}
        assertEquals(0,factoryCalls);assertEquals(0L,count())
    }
    suspend fun inheritedForeignIssuerCannotFallBackToCurrentSession() {
        val sessions=sessionManager();val foreign=sessionManager();val permit=(foreign.issueOperationPermit(1) as AppResult.Success).data
        val service=bound(sessions)
        assertFails {withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)) {capture(service)}}
        assertEquals(0,factoryCalls);assertEquals(0L,count())
    }
    suspend fun inheritedPermitCannotCrossVineyardScope() {
        val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data
        val service=bound(sessions)
        assertFails {withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,20)) {capture(service)}}
        assertEquals(0,factoryCalls);assertEquals(0L,count())
    }
    suspend fun originalWorkerAuthorizationSurvivesOnlyUntilLogout() {
        val sessions=sessionManager()
        val authorizer=com.rncoding.testvineshield.core.domain.usecases.weather.AuthorizeWeatherHistoryBackgroundWorkUseCase(sessions,object : com.rncoding.testvineshield.core.domain.repository.VineyardWeatherLocationRepository {
            override suspend fun getLocation(userId:Long,vineyardId:Long)=com.rncoding.testvineshield.core.domain.datamodels.VineyardWeatherLocation(vineyardId,42.0,23.0)
        })
        val authorized=assertIs<com.rncoding.testvineshield.core.domain.usecases.weather.WeatherHistoryWorkAuthorization.Authorized>(authorizer(1,2))
        sessions.clearSession();sessions.createSession(1)
        val service=bound(sessions)
        assertFails {withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(authorized.permit,authorized.location.vineyardId)) {capture(service)}}
        assertEquals(0,factoryCalls);assertEquals(0L,count())
    }
    suspend fun originalWorkerAuthorizationUsesActualOwnerPermit() {
        val sessions=sessionManager();var lookedUp=false
        val authorizer=com.rncoding.testvineshield.core.domain.usecases.weather.AuthorizeWeatherHistoryBackgroundWorkUseCase(sessions,object : com.rncoding.testvineshield.core.domain.repository.VineyardWeatherLocationRepository {
            override suspend fun getLocation(userId:Long,vineyardId:Long):com.rncoding.testvineshield.core.domain.datamodels.VineyardWeatherLocation? {lookedUp=true;assertEquals(1L,userId);return com.rncoding.testvineshield.core.domain.datamodels.VineyardWeatherLocation(vineyardId,42.0,23.0)}
        })
        assertIs<com.rncoding.testvineshield.core.domain.usecases.weather.WeatherHistoryWorkAuthorization.NotAuthorized>(authorizer(9,2));assertFalse(lookedUp)
        val authorized=assertIs<com.rncoding.testvineshield.core.domain.usecases.weather.WeatherHistoryWorkAuthorization.Authorized>(authorizer(1,2))
        val service=bound(sessions)
        withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(authorized.permit,2)) {assertTrue(service.commit(capture(service),evaluation()))}
        assertTrue(lookedUp);assertEquals(1L,count())
    }

    private suspend fun foregroundExecution(logoutDuringRefresh:Boolean) {
        val sessions=sessionManager();val service=bound(sessions)
        var received:com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext?=null
        val weather=object : com.rncoding.testvineshield.core.domain.repository.WeatherHistoryRepository {
            override fun observeLatestVineyardWeather(vineyardId:Long)=kotlinx.coroutines.flow.emptyFlow<com.rncoding.testvineshield.core.domain.datamodels.WeatherHistoryDomainModel?>()
            override fun observeHistoricalVineyardWeather(vineyardId:Long,startTimestamp:Long)=kotlinx.coroutines.flow.emptyFlow<List<com.rncoding.testvineshield.core.domain.datamodels.WeatherHistoryDomainModel>>()
            override suspend fun refreshWeatherHistory(vineyardId:Long,latitude:Double,longitude:Double):AppResult<com.rncoding.testvineshield.core.domain.datamodels.WeatherHistoryRefreshResult,AppError> {
                received=currentCoroutineContext()[com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext]
                assertEquals(2L,assertNotNull(received).vineyardId)
                if(logoutDuringRefresh) {sessions.clearSession();sessions.createSession(1)}
                yield() // The original authority remains attached across suspension.
                return AppResult.Success(com.rncoding.testvineshield.core.domain.datamodels.WeatherHistoryRefreshResult(2,86_400_001,0,0))
            }
        }
        val evaluator=object : VineyardDiseaseRiskEvaluator {
            override suspend fun evaluateVineyard(vineyardId:Long,calculatedAt:Long):VineyardDiseaseRiskEvaluationSummary {
                assertSame(received,currentCoroutineContext()[com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext])
                assertTrue(service.commit(capture(service),evaluation()))
                return VineyardDiseaseRiskEvaluationSummary(vineyardId,calculatedAt,emptyList())
            }
        }
        val authorizer=com.rncoding.testvineshield.core.domain.usecases.weather.AuthorizeWeatherHistoryBackgroundWorkUseCase(sessions,object : com.rncoding.testvineshield.core.domain.repository.VineyardWeatherLocationRepository {
            override suspend fun getLocation(userId:Long,vineyardId:Long)=com.rncoding.testvineshield.core.domain.datamodels.VineyardWeatherLocation(vineyardId,42.0,23.0)
        })
        val refresh=com.rncoding.testvineshield.core.domain.usecases.weather.RefreshWeatherHistoryAndEvaluateRiskUseCase(weather,evaluator)
        val foreground=com.rncoding.testvineshield.core.domain.usecases.weather.ExecuteForegroundWeatherHistoryRiskUseCase(com.rncoding.testvineshield.core.domain.startup.AppInitializer {},authorizer,refresh)
        val outcome=foreground(1,2)
        assertEquals(if(logoutDuringRefresh) com.rncoding.testvineshield.core.domain.scheduler.ForegroundWeatherOutcome.FAILED else com.rncoding.testvineshield.core.domain.scheduler.ForegroundWeatherOutcome.SUCCESS,outcome)
        assertNull(currentCoroutineContext()[com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext])
        assertEquals(if(logoutDuringRefresh) 0L else 1L,count())
        if(logoutDuringRefresh) assertEquals(0,factoryCalls)
    }
    suspend fun foregroundCarriesPermitThroughWeatherAndRisk()=foregroundExecution(false)
    suspend fun foregroundLogoutDuringRefreshCannotAdoptNewSession()=foregroundExecution(true)


    private suspend fun consent(enabled:Boolean,revision:Long=0,owner:Long=1) = tx.write {sql ->
        val scope=com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertConsentScope(
            owner,if(owner==1L)2 else 20,if(owner==1L)3 else 30,4,type,version,kotlinx.datetime.LocalDate(1970,1,1))
        RiskAlertConsentStore().decide(sql,scope,owner,revision,enabled,100)
    }
    private fun assertNoEvaluationOrState() {
        assertEquals(0L,count())
        driver.open(path).use {c -> c.prepare("SELECT count(*) FROM disease_risk_model_state").use {check(it.step());assertEquals(0L,it.getLong(0))}}
    }
    suspend fun newGrantRejectsPreviouslyOffCapture() {val s=store();val t=capture(s);consent(true);assertFalse(s.commit(t,evaluation()));assertNoEvaluationOrState()}
    suspend fun explicitOffDecisionRejectsMissingDecisionCapture() {val s=store();val t=capture(s);consent(false);assertFalse(s.commit(t,evaluation()));assertNoEvaluationOrState()}
    suspend fun revocationRejectsGrantedCapture() {consent(true);val s=store();val t=capture(s);consent(false,1);assertFalse(s.commit(t,evaluation()));assertNoEvaluationOrState()}
    suspend fun revokeAndGrantAgainCannotReviveOldCapture() {consent(true);val s=store();val t=capture(s);consent(false,1);consent(true,2);assertFalse(s.commit(t,evaluation()));assertNoEvaluationOrState()}
    suspend fun unchangedGrantAllowsNormalRiskSave() {consent(true);val s=store();assertTrue(s.commit(capture(s),evaluation()));assertEquals(1L,count())}
    suspend fun unchangedExplicitOffAllowsNormalRiskSave() {consent(false);val s=store();assertTrue(s.commit(capture(s),evaluation()));assertEquals(1L,count())}
    suspend fun identicalDecisionNoOpDoesNotRejectCapture() {consent(true);val s=store();val t=capture(s);consent(true,1);assertTrue(s.commit(t,evaluation()));assertEquals(1L,count())}
    suspend fun missingAuditHeadStopsBeforeInputFactory() {consent(true);mutate("DELETE FROM risk_alert_consent_audit");assertFailsWith<IllegalStateException>{capture(store())};assertEquals(0,factoryCalls);assertNoEvaluationOrState()}
    suspend fun auditHeadChangeAfterCapturePreventsSave() {consent(true);val s=store();val t=capture(s);mutate("UPDATE risk_alert_consent_audit SET acted_at=101");assertFalse(s.commit(t,evaluation()));assertNoEvaluationOrState()}
    suspend fun deletedConsentAfterCapturePreventsSave() {consent(true);val s=store();val t=capture(s);mutate("DELETE FROM risk_alert_consent_audit");mutate("DELETE FROM risk_alert_consent");assertFalse(s.commit(t,evaluation()));assertNoEvaluationOrState()}
    suspend fun systemRecipeRevocationRejectsCapture() {consent(true);val s=store();val t=capture(s);tx.write {sql ->sql.execute("UPDATE risk_alert_consent SET revision=revision+1,enabled=0,updated_by=NULL,updated_at=101,last_action='MODEL_CHANGED'")};assertFalse(s.commit(t,evaluation()));assertNoEvaluationOrState()}
    suspend fun priorAuditHistoryChangeDoesNotReplaceCurrentHead() {consent(true);consent(false,1);val s=store();val t=capture(s);mutate("UPDATE risk_alert_consent_audit SET acted_at=99 WHERE revision=1");assertTrue(s.commit(t,evaluation()));assertEquals(1L,count())}
    suspend fun unrelatedOwnerConsentDoesNotRejectCapture() {val s=store();val t=capture(s);mutate("INSERT INTO block(block_id,vineyard_id) VALUES(30,20)");mutate("INSERT INTO disease_risk_monitoring_configuration VALUES(20,30,4,'DOWNY_MILDEW_SECONDARY','1970-01-01',1)");consent(true,owner=9);assertTrue(s.commit(t,evaluation()));assertEquals(1L,count())}

    private suspend fun attemptRow():List<String?> {
        val input=assertIs<DiseaseRiskInputResult.Success>(capture(store()).inputResult).input
        val source=tx.read {RiskInputSourceStamp(it).capture(2,3,4,type,0,86_400_000)}
        return listOf("00000000-0000-0000-0000-000000000001","1","2","3","4",type.name,version,RiskAlertConsentPolicy.VERSION,"1","86400002","86400001","0","86400000",RiskCapturedInputCodec.encode(input),source,null,null,"1","CAPTURED",null,null)
    }
    private fun attempts()=driver.open(path).use {c ->c.prepare("SELECT count(*) FROM risk_alert_attempt").use {check(it.step());it.getLong(0)}}
    suspend fun attemptIsDurableBeforeAnyEvaluation() {consent(true);val row=attemptRow();assertEquals(AttemptCaptureOutcome.INSERTED,tx.write {RiskAlertAttemptStore().capture(it,row)});assertEquals(1L,attempts());assertNoEvaluationOrState();val saved=tx.read {RiskAlertAttemptStore().read(it,row[0]!!)};assertEquals(row,saved)}
    suspend fun repeatedCaptureKeyIsIdempotent() {consent(true);val row=attemptRow();tx.write {RiskAlertAttemptStore().capture(it,row)};assertEquals(AttemptCaptureOutcome.DUPLICATE,tx.write {RiskAlertAttemptStore().capture(it,row)});assertEquals(1L,attempts())}
    suspend fun captureKeyBodyConflictCannotOverwrite() {consent(true);val row=attemptRow();tx.write {RiskAlertAttemptStore().capture(it,row)};val changed=row.toMutableList().also {it[9]="86400003"};assertFailsWith<IllegalStateException>{tx.write {RiskAlertAttemptStore().capture(it,changed)}};assertEquals(row,tx.read {RiskAlertAttemptStore().read(it,row[0]!!)})}
    suspend fun changedConsentPreventsAttemptCapture() {consent(true);val row=attemptRow();consent(false,1);assertEquals(AttemptCaptureOutcome.STALE,tx.write {RiskAlertAttemptStore().capture(it,row)});assertEquals(0L,attempts())}
    suspend fun changedSourcePreventsAttemptCapture() {consent(true);val row=attemptRow();mutate("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1");assertEquals(AttemptCaptureOutcome.STALE,tx.write {RiskAlertAttemptStore().capture(it,row)});assertEquals(0L,attempts())}
    suspend fun wrongPreviousStatePreventsAttemptCapture() {consent(true);val row=attemptRow().toMutableList().also {it[15]="bad";it[16]="{}"};assertEquals(AttemptCaptureOutcome.STALE,tx.write {RiskAlertAttemptStore().capture(it,row)});assertEquals(0L,attempts())}
    suspend fun attemptInsertRollsBackOnFailure() {consent(true);val row=attemptRow();assertFailsWith<IllegalStateException>{tx.write {RiskAlertAttemptStore().capture(it,row);error("controlled")}};assertEquals(0L,attempts())}
    suspend fun attemptInsertRollsBackOnCancellation() {consent(true);val row=attemptRow();assertFailsWith<CancellationException>{tx.write {RiskAlertAttemptStore().capture(it,row);throw CancellationException("controlled")}};assertEquals(0L,attempts())}
    suspend fun attemptHistoryKeepsOriginAndRejectsLegacyKinds() {consent(true);val row=attemptRow();tx.write {RiskAlertAttemptStore().capture(it,row)};val capsule=tx.read {captureRiskAttemptHistory(it,1,10,4_194_304)}.single();assertEquals(row,RiskAttemptHistoryCodec.cells(capsule.body));assertEquals(1L,capsule.origin.ownerId);assertFails {InertRiskHistoryCodec.validate(capsule.body,setOf(InertRiskHistoryKind.JOURNAL,InertRiskHistoryKind.CONSENT))};assertEquals(InertRiskHistoryKind.ATTEMPT,InertRiskHistoryCodec.validate(capsule.body,setOf(InertRiskHistoryKind.ATTEMPT)).kind)}
    suspend fun attemptHistoryBoundsFailWithoutTruncation() {consent(true);val row=attemptRow();tx.write {RiskAlertAttemptStore().capture(it,row)};assertFails{tx.read {captureRiskAttemptHistory(it,1,0,4_194_304)}};assertFails{tx.read {captureRiskAttemptHistory(it,1,10,1)}};assertEquals(1L,attempts())}
    suspend fun attemptHistoryDoesNotLeakAcrossOwners() {consent(true);val row=attemptRow();tx.write {RiskAlertAttemptStore().capture(it,row)};assertTrue(tx.read {captureRiskAttemptHistory(it,9,10,4_194_304)}.isEmpty())}
    suspend fun attemptTableRejectsImpossibleTerminalState() {consent(true);val row=attemptRow();tx.write {RiskAlertAttemptStore().capture(it,row)};assertFails{mutate("UPDATE risk_alert_attempt SET revision=2,outcome='COMMITTED'")};assertEquals("CAPTURED",tx.read {RiskAlertAttemptStore().read(it,row[0]!!)}!![18])}
    suspend fun attemptTerminalHistoryUsesAnotherRevisionKey() {consent(true);val row=attemptRow();val terminal=row.toMutableList().also {it[17]="2";it[18]="INTERRUPTED";it[19]="86400003"};assertNotEquals(RiskAttemptHistoryCodec.validate(RiskAttemptHistoryCodec.encode(row)).key,RiskAttemptHistoryCodec.validate(RiskAttemptHistoryCodec.encode(terminal)).key)}
    suspend fun protectionComparisonSupportsHistoryCapsuleBudget() {
        mutate("INSERT INTO risk_alert_archive VALUES(77,2,3,4,1,'opaque-history',100,printf('%.*c',1100000,'x'))")
        driver.open(path).use {a ->driver.open(path).use {b ->
            assertEquals(com.rncoding.testvineshield.core.data.database_protection.ContentVerification.Unsupported,com.rncoding.testvineshield.core.data.database_protection.SQLiteContentVerifier().compare(a,b))
            assertEquals(com.rncoding.testvineshield.core.data.database_protection.ContentVerification.Equal,com.rncoding.testvineshield.core.data.database_protection.SQLiteContentVerifier(4L*1024*1024).compare(a,b))
        }}
    }

    private var allowCompletion=true
    private var failAfter:String?=null
    private var cancelFailure=false
    private fun completionStore(hash:RiskAlertSha256=digest)=RiskAlertAttemptCompletionStore(object:RiskAlertJournalDatabase {
        override suspend fun <T> transaction(block:suspend RiskAlertJournalSql.()->T):T=tx.write {connection ->
            val instrumented=object:RiskAlertJournalSql {
                override suspend fun <R> statement(sql:String,block:(SQLiteStatement)->R):R {
                    val result=connection.statement(sql,block)
                    if(failAfter!=null && sql.startsWith(failAfter!!)) {
                        if(cancelFailure)throw CancellationException("controlled after write")
                        error("controlled after write")
                    }
                    return result
                }
            }
            block(instrumented)
        }
    },{owner,actor ->allowCompletion && owner==actor && owner==1L},hash,DiseaseRiskStateCodec())
    private fun tableCount(table:String)=driver.open(path).use {c ->c.prepare("SELECT count(*) FROM $table").use {check(it.step());it.getLong(0)}}
    private fun assertNoCompletionWrites() {for(table in listOf("disease_risk_evaluation","disease_risk_model_state","risk_alert_stream","risk_alert_receipt","risk_alert_episode","risk_alert_audit"))assertEquals(0L,tableCount(table),table)}
    private suspend fun savedAttempt()=tx.read {RiskAlertAttemptStore().read(it,"00000000-0000-0000-0000-000000000001")}!!
    suspend fun atomicCompletionPersistsEveryLinkedRow() {
        consent(true);val store=completionStore();val ticket=assertNotNull(store.capture(attemptRow(),1))
        assertNoCompletionWrites();assertEquals("CAPTURED",savedAttempt()[18])
        assertEquals(AttemptCompletionOutcome.COMMITTED,store.complete(ticket,evaluation(),1,86400010))
        for(table in listOf("disease_risk_evaluation","risk_alert_stream","risk_alert_receipt","risk_alert_episode","risk_alert_audit"))assertEquals(1L,tableCount(table),table)
        val row=savedAttempt();assertEquals("COMMITTED",row[18]);assertEquals("2",row[17]);assertEquals("86400010",row[19]);assertEquals("1",row[20])
        val history=tx.read {captureRiskAttemptHistory(it,1,10,4194304)}.single();assertEquals(row,RiskAttemptHistoryCodec.cells(history.body))
    }
    suspend fun negativeCompletionStoresCursorWithoutEpisode() {
        consent(true);val store=completionStore();val ticket=assertNotNull(store.capture(attemptRow(),1));val low=evaluation().copy(result=evaluation().result.copy(riskLevel=DiseaseRiskLevel.LOW,event=null))
        assertEquals(AttemptCompletionOutcome.COMMITTED,store.complete(ticket,low,1,86400010));assertEquals(1L,tableCount("risk_alert_stream"));assertEquals(1L,tableCount("risk_alert_receipt"));assertEquals(0L,tableCount("risk_alert_episode"))
    }
    suspend fun lowConfidenceCompletionStoresUnavailableCursor() {
        consent(true);val store=completionStore();val ticket=assertNotNull(store.capture(attemptRow(),1))
        assertEquals(AttemptCompletionOutcome.COMMITTED,store.complete(ticket,evaluation().copy(result=evaluation().result.copy(confidence=DiseaseRiskConfidence.LOW)),1,86400010));assertEquals(0L,tableCount("risk_alert_episode"));assertEquals(1L,tableCount("risk_alert_receipt"))
    }
    suspend fun completionTicketIsSingleUse() {consent(true);val store=completionStore();val t=assertNotNull(store.capture(attemptRow(),1));assertEquals(AttemptCompletionOutcome.COMMITTED,store.complete(t,evaluation(),1,86400010));assertEquals(AttemptCompletionOutcome.REJECTED,store.complete(t,evaluation(),1,86400011));assertEquals(1L,count())}
    suspend fun foreignCompletionIssuerIsRejected() {consent(true);val store=completionStore();val t=assertNotNull(store.capture(attemptRow(),1));assertEquals(AttemptCompletionOutcome.REJECTED,completionStore().complete(t,evaluation(),1,86400010));assertNoCompletionWrites();assertEquals(AttemptCompletionOutcome.COMMITTED,store.complete(t,evaluation(),1,86400010))}
    suspend fun duplicateCaptureNeverIssuesExecutionTicket() {consent(true);val store=completionStore();val row=attemptRow();assertNotNull(store.capture(row,1));assertNull(store.capture(row,1));assertNoCompletionWrites()}
    suspend fun completionRejectsWrongResultScope() {consent(true);val store=completionStore();val t=assertNotNull(store.capture(attemptRow(),1));assertFailsWith<IllegalArgumentException>{store.complete(t,evaluation().copy(result=evaluation().result.copy(blockId=30)),1,86400010)};assertNoCompletionWrites();assertEquals("CAPTURED",savedAttempt()[18])}
    suspend fun completionRejectsWrongResultTime() {consent(true);val store=completionStore();val t=assertNotNull(store.capture(attemptRow(),1));assertFailsWith<IllegalArgumentException>{store.complete(t,evaluation().copy(result=evaluation().result.copy(calculatedAt=86400002)),1,86400010)};assertNoCompletionWrites()}
    suspend fun revokedConsentOnlyInvalidatesAttempt() {consent(true);val store=completionStore();val t=assertNotNull(store.capture(attemptRow(),1));consent(false,1);assertEquals(AttemptCompletionOutcome.INVALIDATED,store.complete(t,evaluation(),1,86400010));assertNoCompletionWrites();assertEquals("INVALIDATED",savedAttempt()[18])}
    suspend fun changedSourceOnlyInvalidatesAttempt() {consent(true);val store=completionStore();val t=assertNotNull(store.capture(attemptRow(),1));mutate("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1");assertEquals(AttemptCompletionOutcome.INVALIDATED,store.complete(t,evaluation(),1,86400010));assertNoCompletionWrites();assertEquals("INVALIDATED",savedAttempt()[18])}
    suspend fun changedOwnerCannotCompleteOrRewriteAttempt() {consent(true);val store=completionStore();val t=assertNotNull(store.capture(attemptRow(),1));mutate("UPDATE vineyard SET user_id=9 WHERE vineyard_id=2");assertFails {store.complete(t,evaluation(),1,86400010)};assertNoCompletionWrites();assertEquals("CAPTURED",savedAttempt()[18])}
    suspend fun deniedOriginalAuthorityCannotCaptureAttempt() {consent(true);val store=completionStore();val row=attemptRow();allowCompletion=false;assertFails {store.capture(row,1)};assertEquals(0L,attempts());assertNoCompletionWrites()}
    suspend fun deniedOriginalAuthorityCannotCompleteAttempt() {consent(true);val store=completionStore();val t=assertNotNull(store.capture(attemptRow(),1));allowCompletion=false;assertFails {store.complete(t,evaluation(),1,86400010)};assertNoCompletionWrites();assertEquals("CAPTURED",savedAttempt()[18])}
    private suspend fun rollbackCompletion(prefix:String,cancel:Boolean=false) {
        consent(true);val store=completionStore();val t=assertNotNull(store.capture(attemptRow(),1));failAfter=prefix;cancelFailure=cancel
        if(cancel)assertFailsWith<CancellationException>{store.complete(t,evaluation(),1,86400010)} else assertFailsWith<IllegalStateException>{store.complete(t,evaluation(),1,86400010)}
        assertNoCompletionWrites();assertEquals("CAPTURED",savedAttempt()[18]);assertEquals(AttemptCompletionOutcome.REJECTED,store.complete(t,evaluation(),1,86400011))
    }
    suspend fun failureAfterEvaluationRollsBackCompletion()=rollbackCompletion("INSERT INTO disease_risk_evaluation")
    suspend fun failureAfterStreamRollsBackCompletion()=rollbackCompletion("INSERT INTO risk_alert_stream")
    suspend fun failureAfterReceiptRollsBackCompletion()=rollbackCompletion("INSERT INTO risk_alert_receipt")
    suspend fun failureAfterEpisodeRollsBackCompletion()=rollbackCompletion("INSERT INTO risk_alert_episode")
    suspend fun failureAfterAuditRollsBackCompletion()=rollbackCompletion("INSERT INTO risk_alert_audit")
    suspend fun failureAfterTerminalRollsBackCompletion()=rollbackCompletion("UPDATE risk_alert_attempt SET revision=2")
    suspend fun cancellationAfterReceiptRollsBackCompletion()=rollbackCompletion("INSERT INTO risk_alert_receipt",true)
    suspend fun stateAndJournalAreCommittedTogether() {
        type=DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS;version="UC_DAVIS_GUBLER_THOMAS_HOURLY_REVISED_V2"
        mutate("UPDATE disease_risk_monitoring_configuration SET model_type='POWDERY_MILDEW_UC_DAVIS'");consent(true)
        val store=completionStore();val t=assertNotNull(store.capture(attemptRow(),1));val e=evaluation().copy(result=evaluation().result.copy(event=DiseaseRiskEvent.CONIDIAL_RISK_UPDATED),nextState=com.rncoding.testvineshield.core.domain.disease_risk.powdery.PowderyMildewRiskState(true,60,0,kotlinx.datetime.LocalDate(1970,1,1)))
        assertEquals(AttemptCompletionOutcome.COMMITTED,store.complete(t,e,1,86400010));assertEquals(1L,tableCount("disease_risk_model_state"));assertEquals(1L,tableCount("risk_alert_receipt"))
    }
    suspend fun failureAfterStateRollsBackCompletion() {
        type=DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS;version="UC_DAVIS_GUBLER_THOMAS_HOURLY_REVISED_V2"
        mutate("UPDATE disease_risk_monitoring_configuration SET model_type='POWDERY_MILDEW_UC_DAVIS'");consent(true)
        val store=completionStore();val t=assertNotNull(store.capture(attemptRow(),1));failAfter="INSERT INTO disease_risk_model_state"
        val e=evaluation().copy(result=evaluation().result.copy(event=DiseaseRiskEvent.CONIDIAL_RISK_UPDATED),nextState=com.rncoding.testvineshield.core.domain.disease_risk.powdery.PowderyMildewRiskState(true,60,0,kotlinx.datetime.LocalDate(1970,1,1)))
        assertFailsWith<IllegalStateException>{store.complete(t,e,1,86400010)};assertNoCompletionWrites();assertEquals("CAPTURED",savedAttempt()[18])
    }
    suspend fun identicalConcurrentCapturesUseOneReceipt() {
        consent(true);val store=completionStore();val a=attemptRow();val b=a.toMutableList().also {it[0]="00000000-0000-0000-0000-000000000002"}
        val one=assertNotNull(store.capture(a,1));val two=assertNotNull(store.capture(b,1))
        assertEquals(AttemptCompletionOutcome.COMMITTED,store.complete(one,evaluation(),1,86400010));assertEquals(AttemptCompletionOutcome.DUPLICATE,store.complete(two,evaluation(),1,86400011));assertEquals(1L,count());assertEquals(1L,tableCount("risk_alert_receipt"));assertEquals(2L,attempts())
    }
    suspend fun digestCollisionCannotOverwriteCanonicalInput() {
        consent(true);val collision=RiskAlertSha256 {ByteArray(32)};val store=completionStore(collision);val first=attemptRow();val a=assertNotNull(store.capture(first,1));assertEquals(AttemptCompletionOutcome.COMMITTED,store.complete(a,evaluation(),1,86400010))
        mutate("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")
        val second=attemptRow().toMutableList().also {it[0]="00000000-0000-0000-0000-000000000002"};val b=assertNotNull(store.capture(second,1))
        assertFailsWith<IllegalStateException>{store.complete(b,evaluation(),1,86400011)};assertEquals(1L,count());assertEquals(1L,tableCount("risk_alert_receipt"));assertEquals("CAPTURED",tx.read {RiskAlertAttemptStore().read(it,second[0]!!)}!![18])
    }
    suspend fun identityExcludesCaptureAndCalculationMetadata() {consent(true);val row=attemptRow();val other=row.toMutableList().also {it[0]="00000000-0000-0000-0000-000000000002";it[9]="86400004";it[10]="86400003"};val f=RiskAttemptIdentityFactory(digest);assertEquals(f.create(row,"generation-1"),f.create(other,"generation-1"))}
    suspend fun identityIncludesPreviousStateSourcePolicyAndConsent() {
        consent(true);val row=attemptRow();val f=RiskAttemptIdentityFactory(digest);val original=f.create(row,"generation-1")
        for(i in listOf(7,8,14,16)) {val changed=row.toMutableList();when(i) {7 ->changed[i]="next-policy";8 ->changed[i]="2";14 ->changed[i]=row[i]+"x";16 ->{changed[15]="state";changed[16]="{}"}}
            assertNotEquals(original.fingerprint,f.create(changed,"generation-1").fingerprint)
        }
        assertNotEquals(original.scope,f.create(row,"generation-2").scope)
    }
    suspend fun oversizedCanonicalIdentityFailsBeforeAttemptInsert() {consent(true);val row=attemptRow().toMutableList().also {it[14]="risk-input-source-v2;"+"x".repeat(1_048_540)};assertFailsWith<IllegalArgumentException>{completionStore().capture(row,1)};assertEquals(0L,attempts());assertNoCompletionWrites()}
    suspend fun platformSha256MatchesStandardVectors() {
        val f=RiskAttemptIdentityFactory(digest)
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",f.hash(byteArrayOf()))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",f.hash("abc".encodeToByteArray()))
        assertEquals("cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",f.hash("a".repeat(1_000_000).encodeToByteArray()))
    }
    suspend fun badDigestLengthFailsBeforeAttemptInsert() {consent(true);assertFailsWith<IllegalStateException>{completionStore(RiskAlertSha256 {ByteArray(31)}).capture(attemptRow(),1)};assertEquals(0L,attempts())}

    suspend fun changedJournalCursorRejectsDelayedDifferentDecision() {
        consent(true);val store=completionStore();val row=attemptRow();val other=row.toMutableList().also {it[0]="00000000-0000-0000-0000-000000000002"}
        val a=assertNotNull(store.capture(row,1));val b=assertNotNull(store.capture(other,1));assertEquals(AttemptCompletionOutcome.COMMITTED,store.complete(a,evaluation(),1,86400010))
        val low=evaluation().copy(result=evaluation().result.copy(riskLevel=DiseaseRiskLevel.LOW,event=null))
        assertEquals(AttemptCompletionOutcome.INVALIDATED,store.complete(b,low,1,86400011));assertEquals(1L,count());assertEquals(1L,tableCount("risk_alert_receipt"));assertEquals("INVALIDATED",tx.read {RiskAlertAttemptStore().read(it,other[0]!!)}!![18])
    }
    suspend fun retryMetadataLinksOriginalCommittedEvaluation() {
        consent(true);val store=completionStore();val row=attemptRow();val other=row.toMutableList().also {it[0]="00000000-0000-0000-0000-000000000002";it[9]="86400004";it[10]="86400003"}
        val a=assertNotNull(store.capture(row,1));val b=assertNotNull(store.capture(other,1));assertEquals(AttemptCompletionOutcome.COMMITTED,store.complete(a,evaluation(),1,86400010))
        assertEquals(AttemptCompletionOutcome.DUPLICATE,store.complete(b,evaluation().copy(result=evaluation().result.copy(calculatedAt=86400003)),1,86400011));assertEquals(1L,count())
        val prior=savedAttempt();val retry=tx.read {RiskAlertAttemptStore().read(it,other[0]!!)}!!;assertEquals(prior[20],retry[20]);assertEquals("86400003",retry[10])
    }
    suspend fun completionCaptureFailureDoesNotPublishAttempt() {
        consent(true);val row=attemptRow();failAfter="INSERT INTO risk_alert_attempt";assertFailsWith<IllegalStateException>{completionStore().capture(row,1)};assertEquals(0L,attempts());assertNoCompletionWrites()
    }
    suspend fun canonicalIdentityPreservesUnicodeNulAndMissingState() {
        consent(true);val row=attemptRow().toMutableList().also {it[14]=it[14]+"\u0000Лоза🌱"};val f=RiskAttemptIdentityFactory(digest);val a=f.create(row,"generation-1")
        assertTrue(a.body.contains("\\u0000"));assertEquals(a,f.create(row.toList(),"generation-1"))
        val state=row.toMutableList().also {it[15]="state";it[16]="null"};assertNotEquals(a.fingerprint,f.create(state,"generation-1").fingerprint)
    }

    private suspend fun boundAttemptRows()=tx.read {captureRiskAttemptHistory(it,1,100,4194304).map {capsule ->RiskAttemptHistoryCodec.cells(capsule.body)}}
    suspend fun productionBoundCaptureIsDurableBeforeModel() {
        consent(true);val service=bound(sessionManager());val ticket=capture(service);assertEquals(0,readerLeases);assertNoCompletionWrites()
        assertEquals("CAPTURED",boundAttemptRows().single()[18]);assertEquals("86400010",boundAttemptRows().single()[9]);assertEquals("1",boundAttemptRows().single()[1])
        assertTrue(service.commit(ticket,evaluation()));assertEquals("COMMITTED",boundAttemptRows().single()[18]);assertEquals(1L,tableCount("risk_alert_receipt"));assertEquals(1L,tableCount("risk_alert_episode"));assertEquals(1L,count())
    }
    suspend fun productionOffCaptureKeepsOrdinaryRiskBehavior() {consent(false);val service=bound(sessionManager());val ticket=capture(service);assertEquals(0L,attempts());assertTrue(service.commit(ticket,evaluation()));assertEquals(1L,count());assertEquals(0L,tableCount("risk_alert_stream"))}
    suspend fun productionMissingConsentNeverCreatesAttempt() {val service=bound(sessionManager());assertTrue(service.commit(capture(service),evaluation()));assertEquals(0L,attempts());assertEquals(0L,tableCount("risk_alert_receipt"))}
    suspend fun productionRevocationInvalidatesWithoutEvaluation() {consent(true);val service=bound(sessionManager());val ticket=capture(service);consent(false,1);assertFalse(service.commit(ticket,evaluation()));assertNoCompletionWrites();assertEquals("INVALIDATED",boundAttemptRows().single()[18])}
    suspend fun productionSourceChangeInvalidatesWithoutEvaluation() {consent(true);val service=bound(sessionManager());val ticket=capture(service);mutate("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1");assertFalse(service.commit(ticket,evaluation()));assertNoCompletionWrites();assertEquals("INVALIDATED",boundAttemptRows().single()[18])}
    suspend fun productionLogoutCannotCompleteDurableAttempt() {consent(true);val sessions=sessionManager();val service=bound(sessions);val ticket=capture(service);sessions.clearSession();assertFalse(service.commit(ticket,evaluation()));assertNoCompletionWrites();assertEquals("CAPTURED",boundAttemptRows().single()[18])}
    suspend fun productionReloginCannotAdoptDurableAttempt() {consent(true);val sessions=sessionManager();val service=bound(sessions);val ticket=capture(service);sessions.clearSession();sessions.createSession(1);assertFalse(service.commit(ticket,evaluation()));assertNoCompletionWrites();assertEquals("CAPTURED",boundAttemptRows().single()[18])}
    suspend fun productionGrantCannotRetrofitOffCapture() {val service=bound(sessionManager());val ticket=capture(service);consent(true);assertFalse(service.commit(ticket,evaluation()));assertEquals(0L,attempts());assertNoCompletionWrites()}
    suspend fun productionRejectsUnregisteredSameVersionModel() {
        val service=bound(sessionManager());val substitute=object:DiseaseRiskModel {override val modelType=type;override val modelVersion=version;override fun evaluate(input:DiseaseRiskInput,previousState:DiseaseRiskModelState?,calculatedAt:Long)=evaluation()}
        assertFailsWith<IllegalStateException>{service.capture(substitute,2,3,4,86400001)};assertEquals(0,factoryCalls);assertEquals(0L,attempts())
    }
    suspend fun productionTypedInputFailureDoesNotInventAttempt() {consent(true);partial=true;val service=bound(sessionManager());val ticket=capture(service);assertIs<DiseaseRiskInputResult.InsufficientWeather>(ticket.inputResult);assertFalse(service.commit(ticket,evaluation()));assertNoCompletionWrites();assertEquals(0L,attempts())}
    suspend fun productionFutureCalculationFailsBeforeDurableCapture() {consent(true);val service=bound(sessionManager());assertFailsWith<IllegalArgumentException>{service.capture(model,2,3,4,86400020)};assertNoCompletionWrites();assertEquals(0L,attempts())}
    suspend fun productionDuplicateTicketsShareOneEvaluation() {consent(true);val service=bound(sessionManager());val a=capture(service);val b=capture(service);assertTrue(service.commit(a,evaluation()));assertTrue(service.commit(b,evaluation()));assertEquals(1L,count());assertEquals(1L,tableCount("risk_alert_receipt"));assertEquals(listOf("COMMITTED","COMMITTED"),boundAttemptRows().map {it[18]})}
    suspend fun productionSingleTicketCannotWriteTwice() {consent(true);val service=bound(sessionManager());val t=capture(service);assertTrue(service.commit(t,evaluation()));assertFalse(service.commit(t,evaluation()));assertEquals(1L,count())}
    suspend fun productionWorkerPermitCannotBeReplacedAfterLogout() {
        consent(true);val sessions=sessionManager();val permit=assertIs<AppResult.Success<com.rncoding.testvineshield.core.domain.security.SessionOperationPermit>>(sessions.issueOperationPermit(1)).data
        val service=bound(sessions);val ticket=withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)) {capture(service)}
        sessions.clearSession();sessions.createSession(1);assertFalse(service.commit(ticket,evaluation()));assertNoCompletionWrites();assertEquals("CAPTURED",boundAttemptRows().single()[18])
    }
    suspend fun productionReceiptFailureRollsBackEverything() {
        consent(true);val service=bound(sessionManager());val t=capture(service);boundFailureAfter="INSERT INTO risk_alert_receipt"
        assertFailsWith<IllegalStateException>{service.commit(t,evaluation())};assertNoCompletionWrites();assertEquals("CAPTURED",boundAttemptRows().single()[18]);assertFalse(service.commit(t,evaluation()))
    }
    suspend fun productionTerminalFailureRollsBackEverything() {
        consent(true);val service=bound(sessionManager());val t=capture(service);boundFailureAfter="UPDATE risk_alert_attempt SET revision=2"
        assertFailsWith<IllegalStateException>{service.commit(t,evaluation())};assertNoCompletionWrites();assertEquals("CAPTURED",boundAttemptRows().single()[18])
    }

    suspend fun productionChangedInputBeforeWriterStopsBeforeModel() {
        consent(true);val service=bound(sessionManager());afterReadersRelease={mutate("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")}
        val engine=com.rncoding.testvineshield.core.data.disease_risk.DiseaseRiskEngineImpl(DiseaseRiskModelRegistry(listOf(model)),service,DiseaseRiskEvaluationCoordinator())
        assertIs<DiseaseRiskEngineResult.Failure>(engine.evaluate(type,4,2,3,86400001));assertEquals(0,modelCalls);assertEquals(0L,attempts());assertNoCompletionWrites()
    }
    suspend fun productionEngineUsesActualRegisteredModelAndAtomicSave() {
        consent(true);val service=bound(sessionManager());val engine=com.rncoding.testvineshield.core.data.disease_risk.DiseaseRiskEngineImpl(DiseaseRiskModelRegistry(listOf(model)),service,DiseaseRiskEvaluationCoordinator())
        assertIs<DiseaseRiskEngineResult.Success>(engine.evaluate(type,4,2,3,86400001));assertEquals(1,modelCalls);assertEquals("COMMITTED",boundAttemptRows().single()[18]);assertEquals(1L,tableCount("risk_alert_receipt"))
    }
    suspend fun productionModelFailureLeavesPendingHistoryWithoutFakeResult() {
        consent(true);throwFromModel=true;val service=bound(sessionManager());val engine=com.rncoding.testvineshield.core.data.disease_risk.DiseaseRiskEngineImpl(DiseaseRiskModelRegistry(listOf(model)),service,DiseaseRiskEvaluationCoordinator())
        assertIs<DiseaseRiskEngineResult.Failure>(engine.evaluate(type,4,2,3,86400001));assertEquals(1,modelCalls);assertEquals("CAPTURED",boundAttemptRows().single()[18]);assertNoCompletionWrites()
    }

    private var startupNow=86_400_020L
    private val restartClock=object:AppClock {override fun nowMillis()=startupNow;override fun today(timeZoneId:String)=kotlinx.datetime.LocalDate(1970,1,2)}
    private fun restartReconciler()=RoomRiskAlertAttemptStartupReconciler(tx,restartClock)
    private suspend fun seedPendingAttempts(amount:Int=1):List<String?> {
        consent(true);val base=attemptRow();tx.write {sql ->
            assertEquals(AttemptCaptureOutcome.INSERTED,RiskAlertAttemptStore().capture(sql,base))
            for(i in 2..amount) {
                val row=base.toMutableList().also {it[0]="00000000-0000-0000-0000-"+i.toString(16).padStart(12,'0')}
                val values:List<Any?> =row.mapIndexed {index,value ->if(value==null)null else if(index in RiskAttemptHistoryCodec.numeric)value.toLong() else value}
                sql.execute("INSERT INTO risk_alert_attempt(${RiskAlertAttemptSchema.columns.joinToString(",")}) VALUES(${row.indices.joinToString(","){"?${it+1}"}})",*values.toTypedArray())
            }
        };return base
    }
    private fun attemptCount(outcome:String)=driver.open(path).use {c ->c.prepare("SELECT count(*) FROM risk_alert_attempt WHERE outcome=?1").use {it.bindText(1,outcome);check(it.step());it.getLong(0)}}
    suspend fun startupInterruptsPendingWithoutInventingEvaluation() {
        val row=seedPendingAttempts();val result=restartReconciler().reconcile();assertEquals(1L,result.interrupted);assertEquals(0L,result.retainedForClock)
        val saved=savedAttempt();assertEquals(row.take(17),saved.take(17));assertEquals("2",saved[17]);assertEquals("INTERRUPTED",saved[18]);assertEquals(startupNow.toString(),saved[19]);assertNull(saved[20]);assertNoCompletionWrites()
    }
    suspend fun startupEmptyDatabaseDoesNotInventHistory() {assertEquals(0L,restartReconciler().reconcile().interrupted);assertEquals(0L,attempts());assertNoCompletionWrites()}
    suspend fun startupCachedPassDoesNotInterruptCurrentProcessCapture() {
        seedPendingAttempts();assertEquals(1L,startupAttempts.reconcile().interrupted)
        val service=bound(sessionManager());val ticket=capture(service);assertEquals(1L,startupAttempts.reconcile().interrupted)
        assertEquals(1L,attemptCount("CAPTURED"));assertTrue(service.commit(ticket,evaluation()));assertEquals(1L,attemptCount("COMMITTED"));assertEquals(1L,attemptCount("INTERRUPTED"))
    }
    suspend fun startupRuntimeFirstAndLateInitializerShareBarrier() {
        val service=bound(sessionManager());consent(true);val ticket=capture(service)
        val initializer=com.rncoding.testvineshield.core.data.startup.DefaultAppInitializer {startupAttempts.reconcile()}
        initializer.ensureInitialized();assertEquals(1L,attemptCount("CAPTURED"));assertTrue(service.commit(ticket,evaluation()))
    }
    suspend fun startupPreservesTerminalAttemptsAndJournal() {
        consent(true);val store=completionStore();val t=assertNotNull(store.capture(attemptRow(),1));store.complete(t,evaluation(),1,86400010)
        val before=savedAttempt();assertEquals(0L,restartReconciler().reconcile().interrupted);assertEquals(before,savedAttempt());assertEquals(1L,count());assertEquals(1L,tableCount("risk_alert_receipt"))
    }
    suspend fun startupNeverChangesCapturedInputOrConsent() {
        val row=seedPendingAttempts();val source=row[14];restartReconciler().reconcile();assertEquals(source,savedAttempt()[14]);assertEquals(1L,tableCount("risk_alert_consent"));assertEquals(1L,tableCount("risk_alert_consent_audit"));assertEquals(0,modelCalls)
    }
    suspend fun startupClockRollbackRetainsUnknownPendingTime() {
        seedPendingAttempts();startupNow=100L;val result=restartReconciler().reconcile();assertEquals(0L,result.interrupted);assertEquals(1L,result.retainedForClock);assertEquals("CAPTURED",savedAttempt()[18]);assertNull(savedAttempt()[19]);assertNoCompletionWrites()
    }
    suspend fun startupInvalidClockFailsWithoutCachingSuccess() {
        seedPendingAttempts();val service=restartReconciler();startupNow=-1;assertFailsWith<IllegalArgumentException>{service.reconcile()};assertEquals("CAPTURED",savedAttempt()[18]);startupNow=86400020;assertEquals(1L,service.reconcile().interrupted)
    }
    suspend fun startupFailureRollsBackBatchAndAllowsSameInstanceRetry() {
        seedPendingAttempts(3);val service=restartReconciler();failInterruptedAt=2
        assertFailsWith<IllegalStateException>{service.reconcile()};assertEquals(3L,attemptCount("CAPTURED"));assertEquals(0L,attemptCount("INTERRUPTED"));failInterruptedAt=null
        assertEquals(3L,service.reconcile().interrupted);assertEquals(3L,attemptCount("INTERRUPTED"));assertNoCompletionWrites()
    }
    suspend fun startupCancellationRollsBackWithoutConsumingFutureRetry() {
        seedPendingAttempts(2);val service=restartReconciler();failInterruptedAt=1;cancelInterrupted=true
        assertFailsWith<CancellationException>{service.reconcile()};assertEquals(2L,attemptCount("CAPTURED"));failInterruptedAt=null;assertEquals(2L,service.reconcile().interrupted)
    }
    suspend fun startupBatchPaginationPreservesEveryAttempt() {
        seedPendingAttempts(130);val result=restartReconciler().reconcile();assertEquals(130L,result.interrupted);assertEquals(130L,attemptCount("INTERRUPTED"));assertEquals(0L,attemptCount("CAPTURED"));assertNoCompletionWrites()
    }
    suspend fun startupPartialBatchProgressIsSafelyRestartable() {
        seedPendingAttempts(130);val service=restartReconciler();failInterruptedAt=130
        assertFailsWith<IllegalStateException>{service.reconcile()};assertEquals(128L,attemptCount("INTERRUPTED"));assertEquals(2L,attemptCount("CAPTURED"));failInterruptedAt=null
        assertEquals(2L,service.reconcile().interrupted);assertEquals(130L,attemptCount("INTERRUPTED"))
    }
    suspend fun startupConcurrentCallersShareOneSuccessfulPass()=coroutineScope {
        seedPendingAttempts();val service=restartReconciler();val one=async(Dispatchers.IO) {service.reconcile()};val two=async(Dispatchers.IO) {service.reconcile()}
        assertEquals(one.await(),two.await());assertEquals(1,interruptedUpdates);assertEquals(1L,attemptCount("INTERRUPTED"))
    }
    suspend fun startupHistoryReexportsAsInertInterruptedCapsule() {
        seedPendingAttempts();restartReconciler().reconcile();val capsule=tx.read {captureRiskAttemptHistory(it,1,10,4194304)}.single();assertEquals("INTERRUPTED",RiskAttemptHistoryCodec.cells(capsule.body)[18]);assertEquals(InertRiskHistoryKind.ATTEMPT,InertRiskHistoryCodec.validate(capsule.body,InertRiskHistoryKind.entries.toSet()).kind);assertNoCompletionWrites()
    }
    suspend fun startupDoesNotParseOrTrustLargeInputBodies() {
        seedPendingAttempts();mutate("UPDATE risk_alert_attempt SET input_snapshot=printf('%.*c',1500000,'x')");assertEquals(1L,restartReconciler().reconcile().interrupted)
        driver.open(path).use {c ->c.prepare("SELECT length(CAST(input_snapshot AS BLOB)),outcome FROM risk_alert_attempt").use {check(it.step());assertEquals(1500000L,it.getLong(0));assertEquals("INTERRUPTED",it.getText(1))}};assertNoCompletionWrites()
    }
    suspend fun startupRejectsMalformedCaptureKeyWithoutMutation() {
        seedPendingAttempts();mutate("UPDATE risk_alert_attempt SET capture_key=''");assertFailsWith<IllegalStateException>{restartReconciler().reconcile()};assertEquals(1L,attemptCount("CAPTURED"));assertNoCompletionWrites()
    }

    private suspend fun activeGapSeries():DiseaseRiskInputSnapshots {
        consent(true);val service=bound(sessionManager());assertTrue(service.commit(capture(service),evaluation()));return service
    }
    private suspend fun gapSeries():StoredRiskAlertSeries=tx.read {sql ->
        val observed=RiskInputGapStore.observe(sql,1,2,3,4,type).single()
        RiskAlertJournalStore(object:RiskAlertJournalDatabase {override suspend fun <T> transaction(block:suspend RiskAlertJournalSql.()->T):T=block(sql)},{owner,actor ->owner==1L && actor==1L}).load(observed.scope,1)!!
    }
    suspend fun inputGapInvalidatesExistingPositiveWithoutNegativeResult() {
        val service=activeGapSeries();partial=true;val captured=capture(service);assertIs<DiseaseRiskInputResult.InsufficientWeather>(captured.inputResult)
        val state=gapSeries();assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.GeneratedRiskAlertStatus.INVALIDATED,state.value.episode!!.status)
        assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason.COVERAGE_GAP,state.inputGap);assertTrue(state.coverageUncertain)
        assertIs<com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertAssessment.Positive>(state.value.latest)
        assertEquals(1L,count());assertEquals(1L,tableCount("risk_alert_receipt"));assertEquals(2L,tableCount("risk_alert_audit"));assertEquals(0,modelCalls)
    }
    suspend fun inputGapNoNewWeatherKeepsPriorClaimUnchanged() {
        val service=activeGapSeries();val before=gapSeries();forcedInput=DiseaseRiskInputResult.NoNewWeather;assertEquals(DiseaseRiskInputResult.NoNewWeather,capture(service).inputResult)
        assertEquals(before.revision,gapSeries().revision);assertEquals(RiskAlertJournalCodec.encodeState(before.value),RiskAlertJournalCodec.encodeState(gapSeries().value));assertEquals(1L,tableCount("risk_alert_audit"));assertFalse(gapSeries().coverageUncertain)
    }
    suspend fun inputGapRepeatedFailureDoesNotDuplicateAudit() {
        val service=activeGapSeries();partial=true;capture(service);val first=gapSeries();capture(service);assertEquals(first.revision,gapSeries().revision);assertEquals(RiskAlertJournalCodec.encodeState(first.value),RiskAlertJournalCodec.encodeState(gapSeries().value));assertEquals(2L,tableCount("risk_alert_audit"))
    }
    suspend fun inputGapInvalidatesEarlierPendingTicketWithoutAnyStream() {
        consent(true);val service=bound(sessionManager());val pending=capture(service);partial=true;capture(service)
        assertEquals(1L,attemptCount("INVALIDATED"));assertFalse(service.commit(pending,evaluation()));assertNoCompletionWrites()
    }
    suspend fun inputGapBlocksDelayedPositiveAfterExistingStream() {
        val service=activeGapSeries();val pending=capture(service);partial=true;capture(service);assertFalse(service.commit(pending,evaluation()));assertEquals(1L,count());assertTrue(gapSeries().coverageUncertain);assertEquals(1L,attemptCount("INVALIDATED"))
    }
    suspend fun inputGapWeatherChangeAfterReaderRejectsStaleFailure() {
        val service=activeGapSeries();partial=true;afterReadersRelease={mutate("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")}
        assertFailsWith<IllegalStateException>{capture(service)};assertEquals(1L,gapSeries().revision);assertFalse(gapSeries().coverageUncertain);assertEquals(1L,tableCount("risk_alert_audit"))
    }
    suspend fun inputGapCursorChangeAfterReaderRejectsStaleFailure() {
        val service=activeGapSeries();partial=true;afterReadersRelease={mutate("UPDATE risk_alert_stream SET revision=revision+1")}
        assertFailsWith<IllegalStateException>{capture(service)};assertEquals(1L,tableCount("risk_alert_audit"));assertEquals(1L,count())
    }
    suspend fun inputGapConfigurationDisabledUsesTypedInvalidation() {
        val service=activeGapSeries();mutate("UPDATE disease_risk_monitoring_configuration SET enabled=0");forcedInput=DiseaseRiskInputResult.MonitoringDisabled(2,3,4,type)
        assertIs<DiseaseRiskInputResult.MonitoringDisabled>(capture(service).inputResult);assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason.CONFIGURATION_CHANGED,gapSeries().inputGap);assertEquals(1L,count())
    }
    suspend fun inputGapMissingConfigurationPreservesHistoricalStream() {
        val service=activeGapSeries();mutate("DELETE FROM disease_risk_monitoring_configuration");forcedInput=DiseaseRiskInputResult.MissingMonitoringConfiguration(2,3,4,type)
        assertIs<DiseaseRiskInputResult.MissingMonitoringConfiguration>(capture(service).inputResult);assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason.CONFIGURATION_CHANGED,gapSeries().inputGap);assertEquals(1L,tableCount("risk_alert_receipt"))
    }
    suspend fun inputGapInsufficientStageDoesNotResolveEpisode() {
        val service=activeGapSeries();forcedInput=DiseaseRiskInputResult.InsufficientStageEvidence;capture(service);val state=gapSeries()
        assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.GeneratedRiskAlertStatus.INVALIDATED,state.value.episode!!.status);assertNull(state.value.episode!!.closedBy);assertTrue(state.coverageUncertain)
    }
    suspend fun inputGapSoilUnavailableDoesNotInventScientificResult() {val service=activeGapSeries();forcedInput=DiseaseRiskInputResult.SoilWetnessEvidenceUnavailable;capture(service);assertEquals(1L,count());assertTrue(gapSeries().coverageUncertain)}
    suspend fun inputGapModelStateIncompatibleDoesNotCallFactory() {
        val service=activeGapSeries();val before=factoryCalls;forcedState=DiseaseRiskPersistence.StateLoadResult.IncompatibleVersion("old",version);val captured=capture(service)
        assertIs<DiseaseRiskPersistence.StateLoadResult.IncompatibleVersion>(captured.loadedState);assertEquals(before,factoryCalls);assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason.MODEL_CHANGED,gapSeries().inputGap)
    }
    suspend fun inputGapInvalidStateCreatesNoAssessment() {val service=activeGapSeries();forcedState=DiseaseRiskPersistence.StateLoadResult.InvalidState("controlled");capture(service);assertTrue(gapSeries().coverageUncertain);assertEquals(1L,count());assertEquals(1L,tableCount("risk_alert_receipt"))}
    private suspend fun failedGapRollsBack(prefix:String) {
        val service=activeGapSeries();val pending=capture(service);partial=true;boundFailureAfter=prefix;assertFailsWith<IllegalStateException>{capture(service)}
        assertEquals(1L,gapSeries().revision);assertFalse(gapSeries().coverageUncertain);assertEquals(1L,attemptCount("CAPTURED"));assertEquals(1L,tableCount("risk_alert_audit"));assertEquals(1L,count())
        boundFailureAfter=null;partial=false;assertTrue(service.commit(pending,evaluation()))
    }
    suspend fun inputGapFailureAfterStreamRollsBackAllEffects()=failedGapRollsBack("UPDATE risk_alert_stream SET")
    suspend fun inputGapFailureAfterEpisodeRollsBackAllEffects()=failedGapRollsBack("UPDATE risk_alert_episode SET")
    suspend fun inputGapFailureAfterAuditRollsBackAllEffects()=failedGapRollsBack("INSERT INTO risk_alert_audit")
    suspend fun inputGapFailureAfterPendingInvalidationRollsBackAllEffects()=failedGapRollsBack("UPDATE risk_alert_attempt SET revision=2,outcome='INVALIDATED'")
    suspend fun inputGapNoPriorStreamCreatesNoFakeAssessment() {consent(true);val service=bound(sessionManager());partial=true;capture(service);assertNoCompletionWrites();assertEquals(0L,attempts())}
    suspend fun inputGapUntrustedErrorMessageIsNotPersisted() {val service=activeGapSeries();forcedInput=DiseaseRiskInputResult.Failure("private-path-DO-NOT-PERSIST");capture(service);driver.open(path).use {c ->c.prepare("SELECT action FROM risk_alert_audit ORDER BY audit_id DESC LIMIT 1").use {check(it.step());assertEquals("INVALIDATE:COVERAGE_GAP",it.getText(0))}}}
    suspend fun inputGapLogoutBeforeCaptureCannotPublishGap() {
        val sessions=sessionManager();consent(true);val service=bound(sessions);assertTrue(service.commit(capture(service),evaluation()));partial=true
        sessions.clearSession();assertFails {capture(service)};assertEquals(1L,tableCount("risk_alert_audit"));assertFalse(gapSeries().coverageUncertain)
    }
    suspend fun inputGapSameWindowReplayDoesNotReviveInvalidatedEpisode() {val service=activeGapSeries();partial=true;capture(service);partial=false;assertTrue(service.commit(capture(service),evaluation()));assertTrue(gapSeries().coverageUncertain);assertEquals(1L,count());assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.GeneratedRiskAlertStatus.INVALIDATED,gapSeries().value.episode!!.status)}
    suspend fun inputGapFreshLaterWindowStartsNewEpisodeAndClearsMarker() {
        val service=activeGapSeries();partial=true;capture(service);partial=false
        mutate("INSERT INTO weather_history(weather_id,vineyard_id,timestamp,temperature_2m,is_day) VALUES(25,2,86400000,20,0)")
        mutate("INSERT INTO weather_history_source VALUES(25,'generation-1',100,42,23,'UTC')")
        automationNow=90000010
        val captured=service.capture(model,2,3,4,90000001)
        assertTrue(service.commit(captured,evaluation().copy(result=evaluation().result.copy(calculatedAt=90000001))))
        assertFalse(gapSeries().coverageUncertain);assertEquals(2L,gapSeries().value.episodeCount);assertEquals(2L,count())
    }
    suspend fun inputGapHistoricalFailureDoesNotInvalidateNewerWindow() {
        val service=activeGapSeries();partial=true;service.capture(model,2,3,4,3600001)
        assertEquals(1L,gapSeries().revision);assertFalse(gapSeries().coverageUncertain);assertEquals(1L,tableCount("risk_alert_audit"))
    }
    suspend fun inputGapPreservesOwnerIsolation() {
        val service=activeGapSeries();mutate("INSERT INTO block(block_id,vineyard_id) VALUES(30,20)");mutate("INSERT INTO disease_risk_monitoring_configuration VALUES(20,30,4,'DOWNY_MILDEW_SECONDARY','1970-01-01',1)")
        partial=true;val sessions=sessionManager();sessionRecord=sessionRecord!!.copy(userId=9);val other=bound(sessions)
        // Controlled input factory fails before reading fixed fixture weather, while the scope is genuinely owner9.
        assertIs<DiseaseRiskInputResult.InsufficientWeather>(other.capture(model,20,30,4,86400001).inputResult)
        assertFalse(gapSeries().coverageUncertain);assertEquals(1L,tableCount("risk_alert_audit"))
    }

    suspend fun inputGapNegativeCursorAlsoReportsUncertaintyWithoutEpisode() {
        consent(true);val service=bound(sessionManager());val negative=evaluation().copy(result=evaluation().result.copy(riskLevel=DiseaseRiskLevel.LOW,event=null));assertTrue(service.commit(capture(service),negative))
        partial=true;capture(service);val stored=gapSeries();assertTrue(stored.coverageUncertain);assertNull(stored.value.episode)
        assertIs<com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertAssessment.Negative>(stored.value.latest);assertEquals(1L,count());assertEquals(0L,tableCount("risk_alert_episode"))
    }
    suspend fun inputGapCancellationAfterAuditRollsBackPendingAndCursor() {
        val service=activeGapSeries();capture(service);partial=true;boundCancelAfter="INSERT INTO risk_alert_audit"
        assertFailsWith<CancellationException>{capture(service)};assertFalse(gapSeries().coverageUncertain);assertEquals(1L,gapSeries().revision);assertEquals(1L,attemptCount("CAPTURED"));assertEquals(1L,tableCount("risk_alert_audit"))
    }
    suspend fun inputGapPendingBudgetRejectsWithoutPartialInvalidation() {
        val service=activeGapSeries();seedPendingAttempts(1025);partial=true
        assertFailsWith<IllegalStateException>{capture(service)};assertFalse(gapSeries().coverageUncertain);assertEquals(1025L,attemptCount("CAPTURED"));assertEquals(0L,attemptCount("INVALIDATED"));assertEquals(1L,tableCount("risk_alert_audit"))
    }
    private suspend fun failureRows(owner:Long=1)=tx.read {captureRiskInputFailureHistory(it,owner,100,4194304).map {capsule ->RiskInputFailureHistoryCodec.cells(capsule.body)}}
    suspend fun failureOnlyCapturePersistsWithoutConsentOrStream() {
        partial=true;capture(bound(sessionManager()));val row=failureRows().single()
        assertEquals("WEATHER_UNAVAILABLE",row[10]);assertEquals("PROTECTED",row[17]);assertEquals("1",row[16]);assertEquals("0",row[11]);assertEquals("86400000",row[12]);assertNoCompletionWrites();assertEquals(0L,attempts())
    }
    suspend fun failureUnknownWindowRemainsNull() {
        forcedInput=DiseaseRiskInputResult.MissingMonitoringConfiguration(2,3,4,type);capture(bound(sessionManager()));val row=failureRows().single()
        assertEquals("CONFIGURATION_MISSING",row[10]);assertNull(row[11]);assertNull(row[12]);assertNoCompletionWrites()
    }
    suspend fun failureRepeatedAttemptsHaveDistinctReceipts() {partial=true;val service=bound(sessionManager());capture(service);capture(service);val rows=failureRows();assertEquals(2,rows.size);assertEquals(2,rows.map {it[0]}.toSet().size)}
    suspend fun failureStaleSourceIsRecordedWithoutInvalidation() {inputGapWeatherChangeAfterReaderRejectsStaleFailure();assertEquals("STALE_SOURCE",failureRows().single()[17])}
    suspend fun failureStaleCursorIsRecordedWithoutInvalidation() {inputGapCursorChangeAfterReaderRejectsStaleFailure();assertEquals("STALE_CURSOR",failureRows().single()[17])}
    suspend fun failureInsertFaultRollsBackGapAndPending() {failedGapRollsBack("INSERT INTO risk_input_failure");assertTrue(failureRows().isEmpty())}
    suspend fun failureInsertCancellationRollsBackEverything() {
        val service=activeGapSeries();capture(service);partial=true;boundCancelAfter="INSERT INTO risk_input_failure"
        assertFailsWith<CancellationException>{capture(service)};assertFalse(gapSeries().coverageUncertain);assertEquals(1L,attemptCount("CAPTURED"));assertTrue(failureRows().isEmpty())
    }
    suspend fun failureDoesNotPersistFreeFormMessage() {forcedInput=DiseaseRiskInputResult.Failure("secret-path-token");capture(bound(sessionManager()));val row=failureRows().single();assertEquals("INPUT_FAILURE",row[10]);assertFalse(row.any {it?.contains("secret-path-token")==true})}
    suspend fun failureNoNewWeatherHasNoReceipt() {forcedInput=DiseaseRiskInputResult.NoNewWeather;capture(bound(sessionManager()));assertTrue(failureRows().isEmpty())}
    suspend fun failureLogoutCannotCreateReceipt() {val sessions=sessionManager();sessions.clearSession();partial=true;assertFails {capture(bound(sessions))};assertTrue(failureRows().isEmpty())}
    suspend fun failureHistoryIsOwnerFilteredAndInert() {partial=true;capture(bound(sessionManager()));assertTrue(failureRows(9).isEmpty());val capsule=tx.read {captureRiskInputFailureHistory(it,1,100,4194304)}.single();assertEquals(InertRiskHistoryKind.INPUT_FAILURE,InertRiskHistoryCodec.validate(capsule.body,InertRiskHistoryKind.entries.toSet()).kind);assertNoCompletionWrites()}
    suspend fun failureDuplicateKeyIsIdempotentButConflictingBodyFails() {partial=true;capture(bound(sessionManager()));val row=failureRows().single();tx.write {sql ->assertFalse(RiskInputFailureStore.insert(sql,row));assertFailsWith<IllegalStateException>{RiskInputFailureStore.insert(sql,row.toMutableList().also {it[17]="STALE_SOURCE"})}};assertEquals(1,failureRows().size)}
    suspend fun failureHistoryBudgetRejectsBeforeReturningPartialRows() {partial=true;capture(bound(sessionManager()));assertFails {tx.read {captureRiskInputFailureHistory(it,1,0,4194304)}};assertFails {tx.read {captureRiskInputFailureHistory(it,1,100,1)}};assertEquals(1,failureRows().size)}

    private fun mutationScope()=RiskSourceMutationScope(2,3,4,type,0,86_400_000)
    private suspend fun sourceEdit(kind:RiskSourceMutationKind=RiskSourceMutationKind.WEATHER,at:Long=86_400_020,edit:suspend(RiskAlertJournalSql)->Unit)=tx.write {sql ->RiskSourceMutationStore.mutate(sql,1,1,listOf(mutationScope()),kind,at,edit)}
    private fun temperature()=driver.open(path).use {c ->c.prepare("SELECT temperature_2m FROM weather_history WHERE weather_id=1").use {check(it.step());it.getDouble(0)}}
    suspend fun sourceWeatherEditInvalidatesClaimAndPendingAtomically() {
        val service=activeGapSeries();val pending=capture(service);val result=sourceEdit {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")}
        assertEquals(RiskSourceMutationOutcome(1,1,1),result);assertEquals(21.0,temperature());assertFalse(service.commit(pending,evaluation()));assertEquals(1L,attemptCount("INVALIDATED"));assertEquals(1L,count())
        val state=gapSeries();assertTrue(state.coverageUncertain);assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason.WEATHER_REPLACED,state.inputGap)
        assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.GeneratedRiskAlertStatus.INVALIDATED,state.value.episode!!.status);assertNull(state.value.episode!!.closedBy)
    }
    suspend fun sourceHostEditUsesEvidenceRevisionReason() {activeGapSeries();val result=sourceEdit(RiskSourceMutationKind.HOST_EVIDENCE) {it.execute("INSERT INTO block_stage_observation VALUES(3,'1970-01-01','flowering')")};assertEquals(1,result.changedScopes);assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason.EVIDENCE_REVISED,gapSeries().inputGap)}
    suspend fun sourceConfigurationEditSharesConsentRevocationTransaction() {activeGapSeries();sourceEdit(RiskSourceMutationKind.CONFIGURATION) {it.execute("UPDATE disease_risk_monitoring_configuration SET enabled=0")};assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason.CONFIGURATION_CHANGED,gapSeries().inputGap);assertEquals(1L,count())}
    suspend fun sourceNoOpDoesNotInvalidateOrBumpRevision() {activeGapSeries();val result=sourceEdit {it.execute("UPDATE weather_history SET temperature_2m=20 WHERE weather_id=1")};assertEquals(RiskSourceMutationOutcome(0,0,0),result);assertEquals(1L,gapSeries().revision);assertFalse(gapSeries().coverageUncertain);assertEquals(1L,tableCount("risk_alert_audit"))}
    suspend fun sourcePendingOnlyNeedsNoInventedStream() {consent(true);val service=bound(sessionManager());capture(service);val result=sourceEdit {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")};assertEquals(RiskSourceMutationOutcome(1,0,1),result);assertEquals(1L,attemptCount("INVALIDATED"));assertNoCompletionWrites()}
    suspend fun sourceWithoutAnyAlertStillAppliesOwnedMutation() {assertEquals(RiskSourceMutationOutcome(1,0,0),sourceEdit {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")});assertEquals(21.0,temperature());assertNoCompletionWrites();assertEquals(0L,attempts())}
    suspend fun sourceForeignActorRejectedBeforeCallback() {var ran=false;assertFailsWith<IllegalArgumentException>{tx.write {RiskSourceMutationStore.mutate(it,1,9,listOf(mutationScope()),RiskSourceMutationKind.WEATHER,86400020) {ran=true}}};assertFalse(ran);assertEquals(20.0,temperature())}
    suspend fun sourceForeignScopeRejectedBeforeCallback() {var ran=false;assertFailsWith<IllegalStateException>{tx.write {RiskSourceMutationStore.mutate(it,9,9,listOf(mutationScope()),RiskSourceMutationKind.WEATHER,86400020) {ran=true}}};assertFalse(ran)}
    suspend fun sourceOwnerTransferIsRejectedAndRolledBack() {activeGapSeries();assertFails {sourceEdit {it.execute("UPDATE vineyard SET user_id=9 WHERE vineyard_id=2")}};assertFalse(gapSeries().coverageUncertain);assertEquals(1L,gapSeries().revision)}
    suspend fun sourceParentDeletionRequiresSeparateProtocol() {activeGapSeries();assertFails {sourceEdit {it.execute("DELETE FROM block WHERE block_id=3")}};assertEquals(1L,gapSeries().revision);assertFalse(gapSeries().coverageUncertain)}
    suspend fun sourceCallbackExceptionRollsBackEdit() {activeGapSeries();assertFailsWith<IllegalStateException>{sourceEdit {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1");error("controlled edit failure")}};assertEquals(20.0,temperature());assertEquals(1L,gapSeries().revision)}
    suspend fun sourceCallbackCancellationRollsBackEdit() {activeGapSeries();assertFailsWith<CancellationException>{sourceEdit {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1");throw CancellationException("controlled edit cancellation")}};assertEquals(20.0,temperature());assertFalse(gapSeries().coverageUncertain)}
    suspend fun sourceAuditFailureRollsBackEditAndInvalidation() {val service=activeGapSeries();capture(service);boundFailureAfter="INSERT INTO risk_alert_audit";assertFailsWith<IllegalStateException>{sourceEdit {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")}};boundFailureAfter=null;assertEquals(20.0,temperature());assertEquals(1L,gapSeries().revision);assertEquals(1L,attemptCount("CAPTURED"))}
    suspend fun sourcePendingFailureRollsBackAuditAndEdit() {val service=activeGapSeries();capture(service);boundFailureAfter="UPDATE risk_alert_attempt SET revision=2,outcome='INVALIDATED'";assertFailsWith<IllegalStateException>{sourceEdit {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")}};boundFailureAfter=null;assertEquals(20.0,temperature());assertEquals(1L,gapSeries().revision);assertEquals(1L,tableCount("risk_alert_audit"));assertEquals(1L,attemptCount("CAPTURED"))}
    suspend fun sourceBackwardsClockRollsBackMutation() {activeGapSeries();assertFails {sourceEdit(at=10) {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")}};assertEquals(20.0,temperature());assertFalse(gapSeries().coverageUncertain)}
    suspend fun sourcePendingClockCheckWorksWithoutStream() {consent(true);capture(bound(sessionManager()));assertFails {sourceEdit(at=10) {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")}};assertEquals(20.0,temperature());assertEquals(1L,attemptCount("CAPTURED"))}
    suspend fun sourceDuplicateScopeRejectedBeforeEdit() {var ran=false;assertFails {tx.write {RiskSourceMutationStore.mutate(it,1,1,listOf(mutationScope(),mutationScope()),RiskSourceMutationKind.WEATHER,86400020) {ran=true}}};assertFalse(ran)}
    suspend fun sourceWeatherRequiresExplicitRange() {var ran=false;assertFails {tx.write {RiskSourceMutationStore.mutate(it,1,1,listOf(RiskSourceMutationScope(2,3,4,type)),RiskSourceMutationKind.WEATHER,86400020) {ran=true}}};assertFalse(ran)}
    suspend fun sourcePendingBudgetFailureRollsBackMutation() {activeGapSeries();seedPendingAttempts(1025);assertFails {sourceEdit {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")}};assertEquals(20.0,temperature());assertEquals(1025L,attemptCount("CAPTURED"));assertFalse(gapSeries().coverageUncertain)}
    suspend fun sourceNegativeCursorAlsoReportsUncertainty() {consent(true);val service=bound(sessionManager());val negative=evaluation().copy(result=evaluation().result.copy(riskLevel=DiseaseRiskLevel.LOW,event=null));assertTrue(service.commit(capture(service),negative));sourceEdit {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")};val state=gapSeries();assertTrue(state.coverageUncertain);assertNull(state.value.episode);assertIs<com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertAssessment.Negative>(state.value.latest)}
    suspend fun sourceRepeatedActualEditsKeepSeparateAuditEvents() {activeGapSeries();sourceEdit {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")};sourceEdit {it.execute("UPDATE weather_history SET temperature_2m=22 WHERE weather_id=1")};assertEquals(3L,gapSeries().revision);assertEquals(3L,tableCount("risk_alert_audit"));assertEquals(1L,count())}
    suspend fun sourceJournalMutationInsideCallbackIsRejected() {activeGapSeries();assertFails {sourceEdit {it.execute("UPDATE risk_alert_stream SET revision=revision+1")}};assertEquals(1L,gapSeries().revision)}
    suspend fun sourceBatchForeignScopeRollsBackBeforeCallback() {var ran=false;assertFails {tx.write {RiskSourceMutationStore.mutate(it,1,1,listOf(mutationScope(),RiskSourceMutationScope(20,30,4,type,0,86400000)),RiskSourceMutationKind.WEATHER,86400020) {ran=true}}};assertFalse(ran)}

    suspend fun sourceBatchHandlesAllSelectedOwnedBlocksOnce() {
        val service=activeGapSeries();capture(service);mutate("INSERT INTO block(block_id,vineyard_id) VALUES(33,2)")
        var calls=0
        val result=tx.write {RiskSourceMutationStore.mutate(it,1,1,listOf(mutationScope(),RiskSourceMutationScope(2,33,4,type,0,86400000)),RiskSourceMutationKind.WEATHER,86400020) {sql ->calls++;sql.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")}}
        assertEquals(1,calls);assertEquals(RiskSourceMutationOutcome(2,1,1),result);assertTrue(gapSeries().coverageUncertain);assertEquals(1L,count())
    }

    private fun monitoringWriter(sessions:SessionManager=sessionManager(),gate:DiseaseRiskEvaluationCoordinator=DiseaseRiskEvaluationCoordinator())=RiskMonitoringConfigurationWriter(tx,sessions,automationClock,gate)
    private fun monitoringConfig(enabled:Boolean=true,date:kotlinx.datetime.LocalDate=kotlinx.datetime.LocalDate(1970,1,1))=DiseaseRiskMonitoringConfiguration(2,3,4,type,date,enabled)
    private fun savedConfiguration()=driver.open(path).use {c ->c.prepare("SELECT monitoring_start_date,enabled FROM disease_risk_monitoring_configuration WHERE vineyard_id=2 AND block_id=3 AND disease_id=4 AND model_type='DOWNY_MILDEW_SECONDARY'").use {s ->if(!s.step())null else Pair(s.getText(0),s.getLong(1))}}
    suspend fun monitoringSaveDisablesAndInvalidatesAtomically() {val service=activeGapSeries();val pending=capture(service);monitoringWriter().save(monitoringConfig(false));assertEquals(Pair("1970-01-01",0L),savedConfiguration());assertEquals(1L,attemptCount("INVALIDATED"));assertFalse(service.commit(pending,evaluation()));assertTrue(gapSeries().coverageUncertain);assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason.CONFIGURATION_CHANGED,gapSeries().inputGap);assertEquals(1L,count())}
    suspend fun monitoringNoOpPreservesCursorAndPending() {val service=activeGapSeries();capture(service);monitoringWriter().save(monitoringConfig());assertEquals(1L,gapSeries().revision);assertFalse(gapSeries().coverageUncertain);assertEquals(1L,attemptCount("CAPTURED"))}
    suspend fun monitoringDateChangeResetsOnlySelectedState() {mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','raw','{}',99)");mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'POWDERY_MILDEW_UC_DAVIS','v','raw','{}',99)");monitoringWriter().save(monitoringConfig(date=kotlinx.datetime.LocalDate(1970,1,2)));assertEquals(Pair("1970-01-02",1L),savedConfiguration());assertEquals(1L,tableCount("disease_risk_model_state"))}
    suspend fun monitoringEnableChangeRetainsSelectedModelState() {mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','raw','{}',99)");monitoringWriter().save(monitoringConfig(false));assertEquals(1L,tableCount("disease_risk_model_state"))}
    suspend fun monitoringDeleteKeepsHistoryAndInvalidatesPending() {val service=activeGapSeries();capture(service);monitoringWriter().delete(2,3,4,type);assertNull(savedConfiguration());assertTrue(gapSeries().coverageUncertain);assertEquals(1L,count());assertEquals(1L,tableCount("risk_alert_receipt"));assertEquals(1L,attemptCount("INVALIDATED"))}
    suspend fun monitoringInsertWithoutPriorConfigPreservesDisabledChoice() {mutate("DELETE FROM disease_risk_monitoring_configuration");monitoringWriter().save(monitoringConfig(false));assertEquals(Pair("1970-01-01",0L),savedConfiguration());assertNoCompletionWrites()}
    suspend fun monitoringLoggedOutWriteIsRejected() {sessionRecord=null;assertFails {monitoringWriter().save(monitoringConfig(false))};assertEquals(Pair("1970-01-01",1L),savedConfiguration())}
    suspend fun monitoringForeignOwnerCannotWrite() {sessionRecord=sessionRecord!!.copy(userId=9);assertFails {monitoringWriter().save(monitoringConfig(false))};assertEquals(Pair("1970-01-01",1L),savedConfiguration())}
    suspend fun monitoringInheritedRevokedPermitIsNotReplaced() {val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;sessions.clearSession();sessions.createSession(1);assertFails {withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)) {monitoringWriter(sessions).save(monitoringConfig(false))}};assertEquals(Pair("1970-01-01",1L),savedConfiguration())}
    suspend fun monitoringWrongVineyardPermitIsRejected() {val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;assertFails {withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,20)) {monitoringWriter(sessions).delete(2,3,4,type)}};assertNotNull(savedConfiguration())}
    suspend fun monitoringForeignPermitIssuerIsRejected() {val sessions=sessionManager();val permit=(sessionManager().issueOperationPermit(1) as AppResult.Success).data;assertFails {withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)) {monitoringWriter(sessions).save(monitoringConfig(false))}};assertEquals(Pair("1970-01-01",1L),savedConfiguration())}
    suspend fun monitoringInheritedValidPermitCanWrite() {val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)) {monitoringWriter(sessions).save(monitoringConfig(false))};assertEquals(Pair("1970-01-01",0L),savedConfiguration())}
    suspend fun monitoringAuditFailureRollsBackConfigurationAndState() {activeGapSeries();mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','raw','{}',99)");boundFailureAfter="INSERT INTO risk_alert_audit";assertFails {monitoringWriter().save(monitoringConfig(date=kotlinx.datetime.LocalDate(1970,1,2)))};boundFailureAfter=null;assertEquals(Pair("1970-01-01",1L),savedConfiguration());assertEquals(1L,tableCount("disease_risk_model_state"));assertEquals(1L,gapSeries().revision)}
    suspend fun monitoringPendingFailureRollsBackConfigurationAndAudit() {val service=activeGapSeries();capture(service);boundFailureAfter="UPDATE risk_alert_attempt SET revision=2,outcome='INVALIDATED'";assertFails {monitoringWriter().save(monitoringConfig(false))};boundFailureAfter=null;assertEquals(Pair("1970-01-01",1L),savedConfiguration());assertEquals(1L,gapSeries().revision);assertEquals(1L,attemptCount("CAPTURED"))}
    suspend fun monitoringCancellationRollsBackSourceEdit() {activeGapSeries();boundCancelAfter="INSERT INTO disease_risk_monitoring_configuration";assertFailsWith<CancellationException>{monitoringWriter().save(monitoringConfig(false))};boundCancelAfter=null;assertEquals(Pair("1970-01-01",1L),savedConfiguration());assertEquals(1L,gapSeries().revision)}
    suspend fun monitoringDeleteFaultRestoresConfigurationAndState() {activeGapSeries();mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','raw','{}',99)");boundFailureAfter="DELETE FROM disease_risk_monitoring_configuration";assertFails {monitoringWriter().delete(2,3,4,type)};boundFailureAfter=null;assertNotNull(savedConfiguration());assertEquals(1L,tableCount("disease_risk_model_state"));assertEquals(1L,gapSeries().revision)}
    suspend fun monitoringBackwardsClockRollsBackEdit() {activeGapSeries();automationNow=1;assertFails {monitoringWriter().save(monitoringConfig(false))};assertEquals(Pair("1970-01-01",1L),savedConfiguration());assertEquals(1L,gapSeries().revision)}
    suspend fun monitoringPendingOnlyInvalidatesWithoutFakeAssessment() {consent(true);capture(bound(sessionManager()));monitoringWriter().save(monitoringConfig(false));assertEquals(1L,attemptCount("INVALIDATED"));assertNoCompletionWrites()}
    private fun addBotrytis()=mutate("INSERT INTO disease(disease_id,is_predefined,workspace_id,code) VALUES(5,1,NULL,'grape_botrytis')")
    suspend fun monitoringDraftCreatesDisabledConfiguration() {addBotrytis();assertEquals(MonitoringDraftSaveOutcome.SAVED,monitoringWriter().saveBotrytisDraft(1,2,3,kotlinx.datetime.LocalDate(1970,1,1)));driver.open(path).use {c ->c.prepare("SELECT enabled FROM disease_risk_monitoring_configuration WHERE disease_id=5").use {check(it.step());assertEquals(0L,it.getLong(0))}};assertNoCompletionWrites()}
    suspend fun monitoringDraftPreservesAlreadyEnabledConfiguration() {addBotrytis();mutate("INSERT INTO disease_risk_monitoring_configuration VALUES(2,3,5,'BOTRYTIS','1970-01-01',1)");assertEquals(MonitoringDraftSaveOutcome.ALREADY_ENABLED,monitoringWriter().saveBotrytisDraft(1,2,3,kotlinx.datetime.LocalDate(1970,1,2)))}
    suspend fun monitoringDraftUnknownBlockHasTypedOutcome() {assertEquals(MonitoringDraftSaveOutcome.BLOCK_UNAVAILABLE,monitoringWriter().saveBotrytisDraft(1,2,999,kotlinx.datetime.LocalDate(1970,1,1)));assertEquals(1L,tableCount("disease_risk_monitoring_configuration"))}
    suspend fun monitoringDraftMissingDiseaseHasTypedOutcome() {assertEquals(MonitoringDraftSaveOutcome.DISEASE_UNAVAILABLE,monitoringWriter().saveBotrytisDraft(1,2,3,kotlinx.datetime.LocalDate(1970,1,1)))}
    suspend fun monitoringDraftDoesNotUseForeignCustomCatalogueCode() {mutate("INSERT INTO workspace VALUES(9,9)");mutate("INSERT INTO disease(disease_id,is_predefined,workspace_id,code) VALUES(5,0,9,'grape_botrytis')");assertEquals(MonitoringDraftSaveOutcome.DISEASE_UNAVAILABLE,monitoringWriter().saveBotrytisDraft(1,2,3,kotlinx.datetime.LocalDate(1970,1,1)))}
    suspend fun monitoringDraftOwnerMustMatchSession() {addBotrytis();assertFails {monitoringWriter().saveBotrytisDraft(9,2,3,kotlinx.datetime.LocalDate(1970,1,1))};assertEquals(1L,tableCount("disease_risk_monitoring_configuration"))}

    private fun weatherRequest()=com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheRequest(2,1,"generation-1","request-token","history",42.0,23.0,"UTC",100)
    private fun seedWeatherRequest(previous:Long?=null) {mutate("DELETE FROM weather_cache_status WHERE vineyard_id=2");mutate("INSERT INTO weather_cache_status(vineyard_id,kind,generation,token,state,attempted_at,succeeded_at,hours,latitude,longitude,time_zone) VALUES(2,'history','generation-1','request-token','started',100,${previous ?: "NULL"},0,42,23,'UTC')")}
    private suspend fun weatherPlan(times:List<Long> =listOf(0,3600000),request:com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheRequest=weatherRequest(),owner:Long=1)=tx.read {RiskWeatherMutationPlanner.select(it,request,owner,times,86400020)}
    suspend fun weatherPlannerSelectsRealRangeAndFirstSuccess() {seedWeatherRequest();val p=weatherPlan()!!;assertTrue(p.firstSuccess);assertEquals(2,p.incomingHours);assertEquals(0L,p.selectedStart);assertEquals(7200000L,p.selectedEnd);assertEquals(listOf(RiskSourceMutationScope(2,3,4,type,0,7200000)),p.scopes)}
    suspend fun weatherPlannerPriorSuccessIsRetained() {seedWeatherRequest(99);assertFalse(weatherPlan()!!.firstSuccess)}
    suspend fun weatherPlannerStaleTokenReturnsNoPlan() {seedWeatherRequest();assertNull(weatherPlan(request=weatherRequest().copy(token="other")))}
    suspend fun weatherPlannerStaleGenerationReturnsNoPlan() {seedWeatherRequest();mutate("UPDATE weather_source SET generation='other'");assertNull(weatherPlan())}
    suspend fun weatherPlannerChangedOwnerReturnsNoPlan() {seedWeatherRequest();mutate("UPDATE vineyard SET user_id=9 WHERE vineyard_id=2");assertNull(weatherPlan())}
    suspend fun weatherPlannerChangedLocationReturnsNoPlan() {seedWeatherRequest();mutate("UPDATE vineyard SET latitude=41 WHERE vineyard_id=2");assertNull(weatherPlan())}
    suspend fun weatherPlannerStatusContextMismatchReturnsNoPlan() {seedWeatherRequest();mutate("UPDATE weather_cache_status SET longitude=22");assertNull(weatherPlan())}
    suspend fun weatherPlannerFinishedRequestCannotBeReused() {seedWeatherRequest();mutate("UPDATE weather_cache_status SET state='succeeded'");assertNull(weatherPlan())}
    suspend fun weatherPlannerRejectsForeignActorBeforeSelection() {seedWeatherRequest();assertFails {weatherPlan(owner=9)}}
    suspend fun weatherPlannerRejectsForecastRequest() {seedWeatherRequest();assertFails {weatherPlan(request=weatherRequest().copy(kind="forecast"))}}
    suspend fun weatherPlannerRejectsDuplicateIncomingHours() {seedWeatherRequest();assertFails {weatherPlan(listOf(0,0))}}
    suspend fun weatherPlannerRejectsIncompleteFutureHour() {seedWeatherRequest();assertFails {weatherPlan(listOf(86400000))}}
    suspend fun weatherPlannerRejectsNegativeTimestamp() {seedWeatherRequest();assertFails {weatherPlan(listOf(-1))}}
    suspend fun weatherPlannerEmptyInputHasNoInventedWindow() {seedWeatherRequest();val p=weatherPlan(emptyList())!!;assertNull(p.selectedStart);assertNull(p.selectedEnd);assertNull(p.scopes.single().weatherStart);assertTrue(p.firstSuccess)}
    suspend fun weatherPlannerIncludesStreamAfterConfigurationRemoval() {activeGapSeries();mutate("DELETE FROM disease_risk_monitoring_configuration");seedWeatherRequest();assertEquals(1,weatherPlan()!!.scopes.size);assertFalse(gapSeries().coverageUncertain);assertEquals(1L,gapSeries().revision)}
    suspend fun weatherPlannerIncludesPendingWithoutConfigOrStream() {consent(true);capture(bound(sessionManager()));mutate("DELETE FROM disease_risk_monitoring_configuration");seedWeatherRequest();assertEquals(1,weatherPlan()!!.scopes.size);assertEquals(1L,attemptCount("CAPTURED"));assertNoCompletionWrites()}
    suspend fun weatherPlannerDeduplicatesConfigStreamAndPendingScopes() {val service=activeGapSeries();capture(service);seedWeatherRequest();assertEquals(1,weatherPlan()!!.scopes.size);assertEquals(1L,gapSeries().revision);assertEquals(1L,attemptCount("CAPTURED"))}
    suspend fun weatherPlannerNoRelevantScopesIsAnEmptyPlan() {mutate("DELETE FROM disease_risk_monitoring_configuration");seedWeatherRequest();assertTrue(weatherPlan()!!.scopes.isEmpty());assertNoCompletionWrites()}
    suspend fun weatherPlannerRejectsMalformedStreamPayload() {activeGapSeries();seedWeatherRequest();mutate("UPDATE risk_alert_stream SET payload='malformed'");assertFails {weatherPlan()};assertEquals(1L,count())}
    suspend fun weatherPlannerRejectsUnknownPendingModelType() {consent(true);capture(bound(sessionManager()));mutate("DELETE FROM disease_risk_monitoring_configuration");mutate("UPDATE risk_alert_attempt SET model_type='UNKNOWN'");seedWeatherRequest();assertFails {weatherPlan()}}
    suspend fun weatherPlannerRejectsUnavailableParentScope() {mutate("INSERT INTO disease_risk_monitoring_configuration VALUES(2,999,4,'BOTRYTIS','1970-01-01',0)");seedWeatherRequest();assertFails {weatherPlan()}}
    suspend fun weatherPlannerRejectsScopeOverflowWithoutWriting() {for(i in 10..137){mutate("INSERT INTO block(block_id,vineyard_id) VALUES($i,2)");mutate("INSERT INTO disease_risk_monitoring_configuration VALUES(2,$i,4,'BOTRYTIS','1970-01-01',0)")};seedWeatherRequest();assertFails {weatherPlan()};assertEquals(0L,attempts());assertNoCompletionWrites()}

    private suspend fun weatherComplete(times:List<Long> =listOf(0,3600000),request:com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheRequest=weatherRequest(),at:Long=86400020,change:suspend(RiskAlertJournalSql)->Unit):RiskWeatherCompletionOutcome? = tx.write {sql ->
        RiskWeatherCompletionStore.complete(sql,request,1,times,at) {change(sql);sql.execute("UPDATE weather_cache_status SET state='succeeded',succeeded_at=?1 WHERE vineyard_id=2 AND kind='history'",at);0}
    }
    suspend fun weatherCompletionNoOpPreservesEpisodeAndPending() {val service=activeGapSeries();capture(service);seedWeatherRequest(99);assertEquals(RiskWeatherCompletionOutcome(0,0,0),weatherComplete {});assertEquals(1L,gapSeries().revision);assertFalse(gapSeries().coverageUncertain);assertEquals(1L,attemptCount("CAPTURED"))}
    suspend fun weatherCompletionReplacementInvalidatesExactDependencies() {val service=activeGapSeries();val pending=capture(service);seedWeatherRequest(99);assertEquals(RiskWeatherCompletionOutcome(0,1,1),weatherComplete {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")});assertTrue(gapSeries().coverageUncertain);assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason.WEATHER_REPLACED,gapSeries().inputGap);assertEquals(1L,attemptCount("INVALIDATED"));assertFalse(service.commit(pending,evaluation()));assertEquals(1L,count())}
    suspend fun weatherCompletionAppendOutsideDependencyKeepsActiveEpisode() {val service=activeGapSeries();capture(service);seedWeatherRequest(99);val at=90000001L;val result=weatherComplete(listOf(86400000),at=at) {it.execute("INSERT INTO weather_history(weather_id,vineyard_id,timestamp,temperature_2m,is_day) VALUES(25,2,86400000,21,0)");it.execute("INSERT INTO weather_history_source VALUES(25,'generation-1',100,42,23,'UTC')")};assertEquals(RiskWeatherCompletionOutcome(0,0,0),result);assertFalse(gapSeries().coverageUncertain);assertEquals(1L,gapSeries().revision);assertEquals(1L,attemptCount("CAPTURED"))}
    suspend fun weatherCompletionFirstResetRetainsLinkedEvaluations() {activeGapSeries();mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','raw','{}',99)");seedWeatherRequest();assertEquals(RiskWeatherCompletionOutcome(0,1,0),weatherComplete {it.execute("DELETE FROM disease_risk_model_state WHERE vineyard_id=2");it.execute(com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheDao.CLEAR_UNLINKED_EVALUATIONS,2L)});assertEquals(1L,count());assertEquals(0L,tableCount("disease_risk_model_state"));assertTrue(gapSeries().coverageUncertain)}
    suspend fun weatherCompletionUnlinkedLegacyEvaluationCanBeCleared() {activeGapSeries();val columns=BackupTablePolicy.tables.single {it.name=="disease_risk_evaluation"}.columns;mutate("INSERT INTO disease_risk_evaluation SELECT "+columns.joinToString(",") {if(it=="evaluation_id")"888" else it}+" FROM disease_risk_evaluation LIMIT 1");assertEquals(2L,count());seedWeatherRequest();weatherComplete {it.execute(com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheDao.CLEAR_UNLINKED_EVALUATIONS,2L)};assertEquals(1L,count());assertFalse(gapSeries().coverageUncertain)}
    suspend fun weatherCompletionLegacyClearAllIsRejectedAndRolledBack() {activeGapSeries();seedWeatherRequest();assertFails {weatherComplete {it.execute("DELETE FROM disease_risk_evaluation")}};assertEquals(1L,count());assertEquals(1L,gapSeries().revision)}
    suspend fun weatherCompletionStaleTokenDoesNotInvokeCallback() {seedWeatherRequest();var ran=false;assertNull(weatherComplete(request=weatherRequest().copy(token="stale")) {ran=true});assertFalse(ran);assertNoCompletionWrites()}
    suspend fun weatherCompletionCallbackFailureRollsBackRowsAndStatus() {activeGapSeries();seedWeatherRequest(99);assertFailsWith<IllegalStateException>{weatherComplete {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1");error("controlled completion failure")}};assertEquals(20.0,temperature());assertFalse(gapSeries().coverageUncertain)}
    suspend fun weatherCompletionCallbackCancellationRollsBack() {activeGapSeries();seedWeatherRequest(99);assertFailsWith<CancellationException>{weatherComplete {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1");throw CancellationException("controlled completion cancellation")}};assertEquals(20.0,temperature());assertEquals(1L,gapSeries().revision)}
    suspend fun weatherCompletionAuditFailureRollsBackCacheAndPending() {val service=activeGapSeries();capture(service);seedWeatherRequest(99);boundFailureAfter="INSERT INTO risk_alert_audit";assertFails {weatherComplete {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")}};boundFailureAfter=null;assertEquals(20.0,temperature());assertEquals(1L,attemptCount("CAPTURED"));assertEquals(1L,gapSeries().revision)}
    suspend fun weatherCompletionPendingFailureRollsBackAllEffects() {val service=activeGapSeries();capture(service);seedWeatherRequest(99);boundFailureAfter="UPDATE risk_alert_attempt SET revision=2,outcome='INVALIDATED'";assertFails {weatherComplete {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")}};boundFailureAfter=null;assertEquals(20.0,temperature());assertEquals(1L,gapSeries().revision);assertEquals(1L,attemptCount("CAPTURED"))}
    suspend fun weatherCompletionPendingOnlyNeedsNoNewAssessment() {consent(true);capture(bound(sessionManager()));seedWeatherRequest(99);assertEquals(RiskWeatherCompletionOutcome(0,0,1),weatherComplete {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")});assertNoCompletionWrites();assertEquals(1L,attemptCount("INVALIDATED"))}
    suspend fun weatherCompletionEmptyInputHasNoInventedWindow() {activeGapSeries();mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','raw','{}',99)");seedWeatherRequest();assertEquals(RiskWeatherCompletionOutcome(0,1,0),weatherComplete(emptyList()) {it.execute("DELETE FROM disease_risk_model_state")});assertTrue(gapSeries().coverageUncertain);assertEquals(1L,count())}
    suspend fun weatherCompletionOwnerChangeInCallbackIsRolledBack() {activeGapSeries();seedWeatherRequest(99);assertFails {weatherComplete {it.execute("UPDATE vineyard SET user_id=9 WHERE vineyard_id=2")}};assertEquals(1L,gapSeries().revision)}
    suspend fun weatherCompletionNoSuccessStatusIsRejected() {seedWeatherRequest(99);assertFails {tx.write {sql ->RiskWeatherCompletionStore.complete(sql,weatherRequest(),1,listOf(0),86400020) {0}}};assertNoCompletionWrites()}
    suspend fun weatherCompletionRejectedDaoResultRollsBack() {seedWeatherRequest(99);assertFails {tx.write {sql ->RiskWeatherCompletionStore.complete(sql,weatherRequest(),1,listOf(0),86400020) {sql.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1");null}}};assertEquals(20.0,temperature())}
    suspend fun weatherCompletionWrongPublicationTokenRollsBack() {seedWeatherRequest(99);assertFails {weatherComplete {it.execute("UPDATE weather_cache_status SET token='other'");it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")}};assertEquals(20.0,temperature())}
    suspend fun weatherCompletionJournalTamperingInCallbackIsRejected() {activeGapSeries();seedWeatherRequest(99);assertFails {weatherComplete {it.execute("UPDATE risk_alert_stream SET revision=revision+1")}};assertEquals(1L,gapSeries().revision)}
    suspend fun weatherCompletionPendingTamperingInCallbackIsRejected() {consent(true);capture(bound(sessionManager()));seedWeatherRequest(99);assertFails {weatherComplete {it.execute("UPDATE risk_alert_attempt SET revision=2,outcome='INVALIDATED',finished_at=86400020")}};assertEquals(1L,attemptCount("CAPTURED"))}
    suspend fun weatherCompletionPendingBudgetStopsBeforeCallback() {seedPendingAttempts(1025);seedWeatherRequest(99);var ran=false;assertFails {weatherComplete {ran=true}};assertFalse(ran);assertEquals(1025L,attemptCount("CAPTURED"))}
    suspend fun weatherCompletionGeneratedHistoryRemainsLinkedAfterReplacement() {activeGapSeries();seedWeatherRequest(99);val links=tx.read {sql ->sql.statement("SELECT evaluation_id FROM risk_alert_receipt") {check(it.step());it.getLong(0)}};weatherComplete {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")};tx.read {sql ->sql.statement("SELECT evaluation_id FROM risk_alert_receipt") {check(it.step());assertEquals(links,it.getLong(0))}};assertEquals(1L,count())}
    suspend fun weatherCompletionNoDependentRecordsCanPublish() {seedWeatherRequest();assertEquals(RiskWeatherCompletionOutcome(0,0,0),weatherComplete {it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")});assertEquals(21.0,temperature());assertNoCompletionWrites()}

    suspend fun weatherCompletionFirstEpisodeEvidenceStillMattersAfterLaterWindow() {
        val service=activeGapSeries()
        mutate("DELETE FROM weather_history_source");mutate("DELETE FROM weather_history")
        for(i in 0..2) {mutate("INSERT INTO weather_history(weather_id,vineyard_id,timestamp,temperature_2m,is_day) VALUES(${i+1},2,${86400000L+i*3600000L},20,0)");mutate("INSERT INTO weather_history_source VALUES(${i+1},'generation-1',100,42,23,'UTC')")}
        automationNow=97200010
        val captured=service.capture(model,2,3,4,97200001)
        assertTrue(service.commit(captured,evaluation().copy(result=evaluation().result.copy(calculatedAt=97200001))))
        val before=gapSeries();assertEquals(1L,before.value.episodeCount);assertEquals(86400000L,before.value.latest.evidence.window.startInclusive);assertEquals(0L,before.value.episode!!.firstEvidence.window.startInclusive)
        seedWeatherRequest(99)
        assertEquals(RiskWeatherCompletionOutcome(0,1,0),weatherComplete(listOf(0),at=97200020) {it.execute("INSERT INTO weather_history(weather_id,vineyard_id,timestamp,temperature_2m,is_day) VALUES(99,2,0,21,0)");it.execute("INSERT INTO weather_history_source VALUES(99,'generation-1',100,42,23,'UTC')")})
        assertTrue(gapSeries().coverageUncertain);assertEquals(before.value.latest.canonicalKey,gapSeries().value.latest.canonicalKey);assertEquals(2L,count())
    }

    suspend fun weatherCompletionInvalidatesOnlyOverlappingPendingWindows() {
        consent(true);val service=bound(sessionManager());val old=capture(service)
        mutate("DELETE FROM weather_history_source");mutate("DELETE FROM weather_history")
        for(i in 0..2) {mutate("INSERT INTO weather_history(weather_id,vineyard_id,timestamp,temperature_2m,is_day) VALUES(${i+1},2,${86400000L+i*3600000L},20,0)");mutate("INSERT INTO weather_history_source VALUES(${i+1},'generation-1',100,42,23,'UTC')")}
        automationNow=97200010;val newer=service.capture(model,2,3,4,97200001);seedWeatherRequest(99)
        assertEquals(RiskWeatherCompletionOutcome(0,0,1),weatherComplete(listOf(0),at=97200020) {it.execute("INSERT INTO weather_history(weather_id,vineyard_id,timestamp,temperature_2m,is_day) VALUES(99,2,0,21,0)");it.execute("INSERT INTO weather_history_source VALUES(99,'generation-1',100,42,23,'UTC')")})
        assertEquals(1L,attemptCount("INVALIDATED"));assertEquals(1L,attemptCount("CAPTURED"));assertFalse(service.commit(old,evaluation()))
        automationNow=97200030;assertTrue(service.commit(newer,evaluation().copy(result=evaluation().result.copy(calculatedAt=97200001))));assertEquals(1L,count())
    }

    private var preparedToken=0
    private var weatherBeginCalls=0;private var weatherCommitCalls=0;private var weatherFailCalls=0
    private var weatherCommitMutation:suspend(RiskAlertJournalSql)->Unit={}
    private var observedWeatherRows:List<com.rncoding.testvineshield.core.data.local.database.entities.WeatherHistoryEntity> =emptyList()
    private fun historyEntity()=com.rncoding.testvineshield.core.data.local.database.entities.WeatherHistoryEntity(1,2,0,20.0,80.0,10.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0,1.0,1.0,1.0,1.0,0.2,0.2,false)
    private val weatherOperations=object:RiskWeatherCacheOperations {
        override suspend fun begin(vineyard:Long,latitude:Double,longitude:Double,zone:String,now:Long):com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheRequest? {
            weatherBeginCalls++;val sql=checkNotNull(active)
            val generation=sql.statement("SELECT generation FROM weather_source WHERE vineyard_id=?1") {s ->s.bindLong(1,vineyard);check(s.step());s.getText(0)}
            val owner=sql.statement("SELECT user_id FROM vineyard WHERE vineyard_id=?1") {s ->s.bindLong(1,vineyard);check(s.step());s.getLong(0)}
            val token="prepared-${++preparedToken}"
            sql.statement("""INSERT INTO weather_cache_status(vineyard_id,kind,generation,token,state,attempted_at,succeeded_at,hours,latitude,longitude,time_zone)
             VALUES(?1,'history',?2,?3,'started',?4,99,0,?5,?6,?7) ON CONFLICT(vineyard_id,kind) DO UPDATE SET generation=excluded.generation,token=excluded.token,state='started',attempted_at=excluded.attempted_at,latitude=excluded.latitude,longitude=excluded.longitude,time_zone=excluded.time_zone""") {s ->s.bindLong(1,vineyard);s.bindText(2,generation);s.bindText(3,token);s.bindLong(4,now);s.bindDouble(5,latitude);s.bindDouble(6,longitude);s.bindText(7,zone);check(!s.step())}
            return com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheRequest(vineyard,owner,generation,token,"history",latitude,longitude,zone,now)
        }
        override suspend fun complete(request:com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheRequest,rows:List<com.rncoding.testvineshield.core.data.local.database.entities.WeatherHistoryEntity>,now:Long):Int? {
            weatherCommitCalls++;val sql=checkNotNull(active);observedWeatherRows=rows;weatherCommitMutation(sql)
            sql.execute("UPDATE weather_cache_status SET state='succeeded',succeeded_at=?1 WHERE vineyard_id=?2 AND kind='history' AND token=?3",now,request.vineyardId,request.token);return 0
        }
        override suspend fun fail(request:com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheRequest,code:String) {
            weatherFailCalls++;checkNotNull(active).execute("UPDATE weather_cache_status SET state='failed',error=?1 WHERE vineyard_id=?2 AND token=?3 AND state='started' AND generation=(SELECT generation FROM weather_source WHERE vineyard_id=?2)",code,request.vineyardId,request.token)
        }
    }
    private fun weatherAccess(sessions:SessionManager=sessionManager())=RoomWeatherHistoryWriteAccess(tx,weatherOperations,sessions,automationClock)
    private suspend fun prepareWeather(access:WeatherHistoryWriteAccess)=assertNotNull(access.begin(2,42.0,23.0,"UTC"))
    private suspend fun commitWeather(access:WeatherHistoryWriteAccess,prepared:PreparedWeatherHistoryWrite)=access.complete(prepared,listOf(historyEntity()),86400000)
    private fun weatherState()=driver.open(path).use {c ->c.prepare("SELECT state FROM weather_cache_status WHERE vineyard_id=2 AND kind='history'").use {check(it.step());it.getText(0)}}
    suspend fun weatherAuthorityActiveOwnerUsesPreservingCompletion() {activeGapSeries();val access=weatherAccess();val ticket=prepareWeather(access);weatherCommitMutation={it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")};assertEquals(0,commitWeather(access,ticket));assertEquals("succeeded",weatherState());assertEquals(1,weatherCommitCalls);assertTrue(gapSeries().coverageUncertain);assertEquals(1L,count())}
    suspend fun weatherAuthorityLogoutDuringHttpCannotCommitOrMarkFailure() {val sessions=sessionManager();val access=weatherAccess(sessions);val ticket=prepareWeather(access);assertNull(active);sessions.clearSession();assertFailsWith<WeatherHistoryAuthorityUnavailable>{commitWeather(access,ticket)};assertFailsWith<WeatherHistoryAuthorityUnavailable>{access.fail(ticket,"interrupted")};assertEquals(0,weatherCommitCalls);assertEquals(0,weatherFailCalls);assertEquals("started",weatherState())}
    suspend fun weatherAuthorityReloginCannotReplaceOriginalTicket() {val sessions=sessionManager();val access=weatherAccess(sessions);val ticket=prepareWeather(access);sessions.clearSession();sessions.createSession(1);assertFailsWith<WeatherHistoryAuthorityUnavailable>{commitWeather(access,ticket)};assertEquals(0,weatherCommitCalls)}
    suspend fun weatherAuthorityMissingSessionStopsBeforeRequest() {sessionRecord=null;assertFailsWith<WeatherHistoryAuthorityUnavailable>{prepareWeather(weatherAccess())};assertEquals(0,weatherBeginCalls)}
    suspend fun weatherAuthorityForeignOwnerStopsBeforeRequest() {sessionRecord=sessionRecord!!.copy(userId=9);assertFails {prepareWeather(weatherAccess())};assertEquals(0,weatherBeginCalls)}
    suspend fun weatherAuthorityInheritedRevokedPermitIsNotReplaced() {val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;sessions.clearSession();sessions.createSession(1);assertFailsWith<WeatherHistoryAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)) {prepareWeather(weatherAccess(sessions))}};assertEquals(0,weatherBeginCalls)}
    suspend fun weatherAuthorityInheritedWrongVineyardIsRejected() {val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;assertFailsWith<WeatherHistoryAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,20)) {prepareWeather(weatherAccess(sessions))}};assertEquals(0,weatherBeginCalls)}
    suspend fun weatherAuthorityInheritedForeignIssuerIsRejected() {val sessions=sessionManager();val permit=(sessionManager().issueOperationPermit(1) as AppResult.Success).data;assertFailsWith<WeatherHistoryAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)) {prepareWeather(weatherAccess(sessions))}};assertEquals(0,weatherBeginCalls)}
    suspend fun weatherAuthorityValidInheritedPermitCompletes() {val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;val access=weatherAccess(sessions);withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)) {assertEquals(0,commitWeather(access,prepareWeather(access)))}}
    suspend fun weatherAuthorityForeignTicketIssuerCannotCommit() {val access=weatherAccess();val ticket=prepareWeather(access);assertFailsWith<WeatherHistoryAuthorityUnavailable>{commitWeather(weatherAccess(),ticket)};assertEquals(0,weatherCommitCalls)}
    suspend fun weatherAuthorityFabricatedTicketCannotCommit() {val access=weatherAccess();val ticket=prepareWeather(access);val fake=object:PreparedWeatherHistoryWrite(){override val request=ticket.request};assertFailsWith<WeatherHistoryAuthorityUnavailable>{commitWeather(access,fake)};assertEquals(0,weatherCommitCalls)}
    suspend fun weatherAuthorityCompletionIsSingleUse() {val access=weatherAccess();val ticket=prepareWeather(access);assertEquals(0,commitWeather(access,ticket));assertNull(commitWeather(access,ticket));assertEquals(1,weatherCommitCalls)}
    suspend fun weatherAuthorityFailureAfterSuccessCannotOverwriteStatus() {val access=weatherAccess();val ticket=prepareWeather(access);commitWeather(access,ticket);access.fail(ticket,"interrupted");assertEquals("succeeded",weatherState());assertEquals(0,weatherFailCalls)}
    suspend fun weatherAuthorityFailureBeforeCompletionIsTerminalForTicket() {val access=weatherAccess();val ticket=prepareWeather(access);access.fail(ticket,"timeout");assertEquals("failed",weatherState());assertNull(commitWeather(access,ticket));assertEquals(0,weatherCommitCalls)}
    suspend fun weatherAuthorityFailureBookkeepingIsSingleUse() {val access=weatherAccess();val ticket=prepareWeather(access);access.fail(ticket,"timeout");access.fail(ticket,"other");assertEquals(1,weatherFailCalls)}
    suspend fun weatherAuthoritySupersededRequestCannotPublish() {val access=weatherAccess();val first=prepareWeather(access);val second=prepareWeather(access);assertNull(commitWeather(access,first));assertEquals(0,weatherCommitCalls);assertEquals(0,commitWeather(access,second))}
    suspend fun weatherAuthorityForeignRowsAreRejectedBeforeWriter() {val access=weatherAccess();val ticket=prepareWeather(access);assertFailsWith<IllegalArgumentException>{access.complete(ticket,listOf(historyEntity().copy(vineyardId=20)),86400000)};assertEquals(0,weatherCommitCalls)}
    suspend fun weatherAuthorityFreezesMappedRowListBeforeCommit() {val access=weatherAccess();val ticket=prepareWeather(access);val rows=mutableListOf(historyEntity());weatherCommitMutation={rows.clear()};assertEquals(0,access.complete(ticket,rows,86400000));assertTrue(rows.isEmpty());assertEquals(1,observedWeatherRows.size)}
    suspend fun weatherAuthorityCompletionClockIsActualAndChecked() {val access=weatherAccess();val ticket=prepareWeather(access);automationNow=1;assertFails {commitWeather(access,ticket)};assertEquals(0,weatherCommitCalls);assertEquals("started",weatherState())}
    suspend fun weatherAuthorityOwnerChangePreventsPublicationAndBookkeeping() {val access=weatherAccess();val ticket=prepareWeather(access);mutate("UPDATE vineyard SET user_id=9 WHERE vineyard_id=2");assertNull(commitWeather(access,ticket));access.fail(ticket,"source_changed");assertEquals(0,weatherCommitCalls);assertEquals(0,weatherFailCalls);assertEquals("started",weatherState())}
    suspend fun weatherAuthorityGenerationChangeMakesTicketStale() {val access=weatherAccess();val ticket=prepareWeather(access);mutate("UPDATE weather_source SET generation='other'");assertNull(commitWeather(access,ticket));assertEquals(0,weatherCommitCalls)}
    suspend fun weatherAuthorityFaultRollsBackAndCannotReplayTicket() {activeGapSeries();val access=weatherAccess();val ticket=prepareWeather(access);weatherCommitMutation={it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1")};boundFailureAfter="INSERT INTO risk_alert_audit";assertFails {commitWeather(access,ticket)};boundFailureAfter=null;assertEquals(20.0,temperature());assertFalse(gapSeries().coverageUncertain);assertNull(commitWeather(access,ticket));assertEquals(1,weatherCommitCalls);access.fail(ticket,"refresh_failed");assertEquals("failed",weatherState())}
    suspend fun weatherAuthorityCancellationRollsBackOriginalWork() {val access=weatherAccess();val ticket=prepareWeather(access);weatherCommitMutation={it.execute("UPDATE weather_history SET temperature_2m=21 WHERE weather_id=1");throw CancellationException("controlled weather cancellation")};assertFailsWith<CancellationException>{commitWeather(access,ticket)};assertEquals(20.0,temperature());assertEquals("started",weatherState())}
    suspend fun weatherAuthorityFailureCodeIsBounded() {val access=weatherAccess();val ticket=prepareWeather(access);access.fail(ticket,"x".repeat(100));driver.open(path).use {c ->c.prepare("SELECT length(error) FROM weather_cache_status WHERE vineyard_id=2").use {check(it.step());assertEquals(40L,it.getLong(0))}}}

    suspend fun weatherAuthorityExpiryDuringHttpStopsCompletion() {val access=weatherAccess();val ticket=prepareWeather(access);sessionRecord=sessionRecord!!.copy(expiresAt=50);assertFailsWith<WeatherHistoryAuthorityUnavailable>{commitWeather(access,ticket)};assertEquals(0,weatherCommitCalls);assertEquals("started",weatherState())}


    private suspend fun contextPlan(owner:Long=1,vineyard:Long=2,block:Long?=null)=tx.read {RiskContextMutationPlanner.select(it,owner,vineyard,block)}
    private fun contextSibling() {mutate("INSERT INTO block(block_id,vineyard_id) VALUES(30,2)");mutate("INSERT INTO disease_risk_monitoring_configuration VALUES(2,30,4,'BOTRYTIS','1970-01-01',0)")}
    suspend fun contextPlannerSelectsOwnedVineyard() {val p=contextPlan();assertEquals(listOf(RiskSourceMutationScope(2,3,4,type)),p.scopes);assertEquals(0,p.selectedStreams);assertEquals(0L,p.pendingAttempts)}
    suspend fun contextPlannerSelectsOwnedBlockOnly() {contextSibling();assertEquals(listOf(3L),contextPlan(block=3).scopes.map {it.blockId})}
    suspend fun contextPlannerIncludesSiblingForVineyard() {contextSibling();assertEquals(listOf(3L,30L),contextPlan().scopes.map {it.blockId})}
    suspend fun contextPlannerNoScopesHasExplicitEmptyPlan() {mutate("DELETE FROM disease_risk_monitoring_configuration");val p=contextPlan();assertTrue(p.scopes.isEmpty());assertEquals(0,p.selectedStreams);assertEquals(0L,p.pendingAttempts)}
    suspend fun contextPlannerKeepsStreamAfterConfigurationRemoval() {activeGapSeries();mutate("DELETE FROM disease_risk_monitoring_configuration");mutate("DELETE FROM risk_alert_consent");val p=contextPlan();assertEquals(1,p.scopes.size);assertEquals(1,p.selectedStreams);assertEquals(1L,gapSeries().revision)}
    suspend fun contextPlannerKeepsPendingAfterConfigurationRemoval() {consent(true);capture(bound(sessionManager()));mutate("DELETE FROM disease_risk_monitoring_configuration");mutate("DELETE FROM risk_alert_consent");val p=contextPlan();assertEquals(1,p.scopes.size);assertEquals(1L,p.pendingAttempts);assertEquals(0,p.selectedStreams)}
    suspend fun contextPlannerIncludesStateWithoutConfiguration() {mutate("DELETE FROM disease_risk_monitoring_configuration");mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','x','{}',99)");assertEquals(1,contextPlan().scopes.size)}
    suspend fun contextPlannerIncludesConsentWithoutConfiguration() {consent(true);mutate("DELETE FROM disease_risk_monitoring_configuration");assertEquals(1,contextPlan().scopes.size)}
    suspend fun contextPlannerIncludesDisabledConfiguration() {mutate("UPDATE disease_risk_monitoring_configuration SET enabled=0");assertEquals(1,contextPlan().scopes.size)}
    suspend fun contextPlannerRejectsForeignVineyardOwner() {assertFails {contextPlan(owner=9)}}
    suspend fun contextPlannerRejectsMissingVineyard() {assertFails {contextPlan(vineyard=999)}}
    suspend fun contextPlannerRejectsWrongBlockParent() {mutate("INSERT INTO block(block_id,vineyard_id) VALUES(99,20)");assertFails {contextPlan(block=99)}}
    suspend fun contextPlannerRejectsUnavailableCandidateBlock() {mutate("INSERT INTO disease_risk_monitoring_configuration VALUES(2,999,4,'BOTRYTIS','1970-01-01',0)");assertFails {contextPlan()}}
    suspend fun contextPlannerRejectsForeignPrivateDisease() {mutate("INSERT INTO workspace VALUES(9,9)");mutate("UPDATE disease SET is_predefined=0,workspace_id=9 WHERE disease_id=4");assertFails {contextPlan()}}
    suspend fun contextPlannerAcceptsOwnedPrivateDisease() {mutate("INSERT INTO workspace VALUES(8,1)");mutate("UPDATE disease SET is_predefined=0,workspace_id=8 WHERE disease_id=4");assertEquals(1,contextPlan().scopes.size)}
    suspend fun contextPlannerRejectsUnknownModel() {mutate("UPDATE disease_risk_monitoring_configuration SET model_type='UNKNOWN'");assertFails {contextPlan()}}
    suspend fun contextPlannerRejectsMalformedModelUtf8() {mutate("UPDATE disease_risk_monitoring_configuration SET model_type=CAST(X'80' AS TEXT)");assertFails {contextPlan()}}
    suspend fun contextPlannerRejectsOversizedModelBeforeDecoding() {mutate("UPDATE disease_risk_monitoring_configuration SET model_type=printf('%.*c',129,'x')");assertFails {contextPlan()}}
    suspend fun contextPlannerRejectsMalformedStream() {activeGapSeries();mutate("UPDATE risk_alert_stream SET payload='malformed'");assertFails {contextPlan()};assertEquals(1L,count())}
    suspend fun contextPlannerRejectsOversizedStreamBeforeDecoding() {activeGapSeries();mutate("UPDATE risk_alert_stream SET payload=printf('%.*c',524289,'x')");assertFails {contextPlan()};assertEquals(1L,count())}
    suspend fun contextPlannerRejectsStreamKeyPayloadMismatch() {activeGapSeries();mutate("UPDATE risk_alert_stream SET stream_key='other-key'");assertFails {contextPlan()}}
    suspend fun contextPlannerRejectsForeignHistoryOwner() {activeGapSeries();mutate("UPDATE risk_alert_stream SET owner_id=9");assertFails {contextPlan()}}
    suspend fun contextPlannerRejectsForeignPendingOwner() {consent(true);capture(bound(sessionManager()));mutate("UPDATE risk_alert_attempt SET owner_id=9");assertFails {contextPlan()}}
    suspend fun contextPlannerRejectsScopeOverflowWithoutWrites() {for(i in 10..137){mutate("INSERT INTO block(block_id,vineyard_id) VALUES($i,2)");mutate("INSERT INTO disease_risk_monitoring_configuration VALUES(2,$i,4,'BOTRYTIS','1970-01-01',0)")};assertFails {contextPlan()};assertNoCompletionWrites()}
    suspend fun contextPlannerDeduplicatesAllScopeSources() {val service=activeGapSeries();capture(service);val p=contextPlan();assertEquals(1,p.scopes.size);assertEquals(1,p.selectedStreams);assertEquals(1L,p.pendingAttempts)}
    suspend fun contextPlannerDoesNotReadUnselectedSiblingPayload() {activeGapSeries();contextSibling();mutate("UPDATE risk_alert_stream SET payload='malformed'");assertEquals(listOf(30L),contextPlan(block=30).scopes.map {it.blockId})}
    suspend fun contextPlannerIgnoresOtherVineyardRows() {mutate("INSERT INTO disease_risk_monitoring_configuration VALUES(20,999,4,'UNKNOWN','1970-01-01',0)");assertEquals(1,contextPlan().scopes.size)}
    suspend fun contextPlannerIsReadOnly() {val service=activeGapSeries();capture(service);val before=gapSeries();val counts=listOf("risk_alert_attempt","risk_alert_receipt","risk_alert_audit","disease_risk_evaluation").map {tableCount(it)};contextPlan();val after=gapSeries();assertEquals(before.revision,after.revision);assertEquals(before.inputGap,after.inputGap);assertEquals(RiskAlertJournalCodec.encodeState(before.value),RiskAlertJournalCodec.encodeState(after.value));assertEquals(counts,listOf("risk_alert_attempt","risk_alert_receipt","risk_alert_audit","disease_risk_evaluation").map {tableCount(it)});assertEquals(1L,attemptCount("CAPTURED"))}
    suspend fun contextPlannerTerminalAttemptsDoNotAddCandidates() {seedPendingAttempts();restartReconciler().reconcile();mutate("DELETE FROM disease_risk_monitoring_configuration");mutate("DELETE FROM risk_alert_consent");val p=contextPlan();assertTrue(p.scopes.isEmpty());assertEquals(0L,p.pendingAttempts)}
    suspend fun contextPlannerRejectsInvalidIds() {assertFailsWith<IllegalArgumentException>{contextPlan(owner=0)};assertFailsWith<IllegalArgumentException>{contextPlan(vineyard=0)};assertFailsWith<IllegalArgumentException>{contextPlan(block=0)}}
    suspend fun contextPlannerCancellationLeavesSourcesUnchanged() {assertFailsWith<CancellationException>{withContext(Job().also {it.cancel()}) {contextPlan()}};assertEquals(1L,tableCount("disease_risk_monitoring_configuration"));assertNoCompletionWrites()}


    private var vineyardWriteCalls=0
    private var vineyardFault=false
    private var vineyardCancel=false
    private var vineyardCallback:suspend(RiskAlertJournalSql)->Unit={}
    private fun vineyardValue()=com.rncoding.testvineshield.core.domain.datamodels.VineyardDomainModel(2,1,"edited",1.0,"BG","Sofia",42.0,23.0,"UTC",null,0,kotlinx.datetime.LocalDate(1970,1,1),kotlinx.datetime.LocalDate(1970,1,1))
    private fun vineyardWriter(sessions:SessionManager=sessionManager(),gate:DiseaseRiskEvaluationCoordinator=DiseaseRiskEvaluationCoordinator())=RiskVineyardContextWriter(tx,sessions,automationClock,gate) {sql,v ->
        vineyardWriteCalls++
        sql.statement("UPDATE vineyard SET name=?1,size=?2,latitude=?3,longitude=?4,time_zone=?5,elevation=?6 WHERE vineyard_id=?7 AND user_id=?8") {statement ->
            val values=arrayOf<Any?>(v.name,v.size,v.latitude,v.longitude,v.timeZone,v.elevation,v.vineyardId,v.userId)
            values.forEachIndexed {i,value ->when(value){null->statement.bindNull(i+1);is String->statement.bindText(i+1,value);is Double->statement.bindDouble(i+1,value);is Long->statement.bindLong(i+1,value);else->error("fixture value")}}
            check(!statement.step())
        }
        val changes=sql.statement("SELECT changes()") {check(it.step());it.getLong(0).toInt()}
        vineyardCallback(sql)
        if(vineyardCancel)throw CancellationException("controlled vineyard cancellation")
        if(vineyardFault)error("controlled vineyard fault")
        changes
    }
    private fun vineyardLatitude()=driver.open(path).use {c ->c.prepare("SELECT latitude FROM vineyard WHERE vineyard_id=2").use {check(it.step());it.getDouble(0)}}
    private fun vineyardState()=driver.open(path).use {c ->c.prepare("SELECT name FROM vineyard WHERE vineyard_id=2").use {check(it.step());if(it.isNull(0))null else it.getText(0)}}
    suspend fun vineyardEditCoordinatesInvalidateClaimAndPending() {val service=activeGapSeries();val ticket=capture(service);assertEquals(1,vineyardWriter().update(vineyardValue().copy(latitude=43.0)));assertEquals(43.0,vineyardLatitude());assertTrue(gapSeries().coverageUncertain);assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason.EVIDENCE_REVISED,gapSeries().inputGap);assertEquals(1L,attemptCount("INVALIDATED"));assertFalse(service.commit(ticket,evaluation()));assertEquals(1L,count())}
    suspend fun vineyardEditMetadataDoesNotInvalidateClaims() {activeGapSeries();assertEquals(1,vineyardWriter().update(vineyardValue().copy(name="renamed",size=2.0)));assertEquals("renamed",vineyardState());assertEquals(1L,gapSeries().revision);assertFalse(gapSeries().coverageUncertain)}
    suspend fun vineyardEditUnchangedContextPreservesPending() {val service=activeGapSeries();capture(service);vineyardWriter().update(vineyardValue());assertEquals(1L,attemptCount("CAPTURED"));assertEquals(1L,tableCount("risk_alert_audit"))}
    suspend fun vineyardEditElevationClearsStateAndCalculations() {activeGapSeries();mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','x','{}',99)");vineyardWriter().update(vineyardValue().copy(elevation=501.5));assertEquals(0L,tableCount("disease_risk_model_state"));assertTrue(gapSeries().coverageUncertain)}
    suspend fun vineyardEditTimezoneInvalidatesClaims() {activeGapSeries();vineyardWriter().update(vineyardValue().copy(timeZone="Europe/Sofia"));assertTrue(gapSeries().coverageUncertain)}
    suspend fun vineyardEditLongitudeInvalidatesClaims() {activeGapSeries();vineyardWriter().update(vineyardValue().copy(longitude=24.0));assertTrue(gapSeries().coverageUncertain)}
    suspend fun vineyardEditEmptyRiskPlanStillUpdatesOwnedSource() {mutate("DELETE FROM disease_risk_monitoring_configuration");assertEquals(1,vineyardWriter().update(vineyardValue().copy(latitude=43.0)));assertEquals(43.0,vineyardLatitude());assertNoCompletionWrites()}
    suspend fun vineyardEditRemovedConfigurationStillFindsHistory() {activeGapSeries();mutate("DELETE FROM disease_risk_monitoring_configuration");mutate("DELETE FROM risk_alert_consent");vineyardWriter().update(vineyardValue().copy(latitude=43.0));assertTrue(gapSeries().coverageUncertain)}
    suspend fun vineyardEditPendingWithoutStreamIsInvalidated() {consent(true);capture(bound(sessionManager()));vineyardWriter().update(vineyardValue().copy(latitude=43.0));assertEquals(1L,attemptCount("INVALIDATED"));assertNoCompletionWrites()}
    suspend fun vineyardEditLoggedOutNeverCallsDao() {sessionRecord=null;assertFailsWith<VineyardContextAuthorityUnavailable>{vineyardWriter().update(vineyardValue())};assertEquals(0,vineyardWriteCalls)}
    suspend fun vineyardEditWrongActiveOwnerNeverCallsDao() {sessionRecord=sessionRecord!!.copy(userId=9);assertFailsWith<VineyardContextAuthorityUnavailable>{vineyardWriter().update(vineyardValue())};assertEquals(0,vineyardWriteCalls)}
    suspend fun vineyardEditMissingOwnedParentReturnsNoRow() {assertEquals(0,vineyardWriter().update(vineyardValue().copy(vineyardId=999)));assertEquals(0,vineyardWriteCalls)}
    suspend fun vineyardEditForeignParentReturnsNoRow() {assertEquals(0,vineyardWriter().update(vineyardValue().copy(vineyardId=20)));assertEquals(0,vineyardWriteCalls)}
    suspend fun vineyardEditInheritedRevokedPermitCannotRenew() {val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;sessions.clearSession();sessions.createSession(1);assertFailsWith<VineyardContextAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)){vineyardWriter(sessions).update(vineyardValue())}};assertEquals(0,vineyardWriteCalls)}
    suspend fun vineyardEditInheritedWrongScopeCannotWrite() {val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;assertFailsWith<VineyardContextAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,20)){vineyardWriter(sessions).update(vineyardValue())}};assertEquals(0,vineyardWriteCalls)}
    suspend fun vineyardEditInheritedForeignIssuerCannotWrite() {val foreign=sessionManager();val permit=(foreign.issueOperationPermit(1) as AppResult.Success).data;assertFailsWith<VineyardContextAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)){vineyardWriter().update(vineyardValue())}};assertEquals(0,vineyardWriteCalls)}
    suspend fun vineyardEditQueueCannotReplaceOriginalSession():Unit=coroutineScope {
        val sessions=sessionManager();val gate=DiseaseRiskEvaluationCoordinator();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val holder=async {gate.withExclusiveEvaluation {entered.complete(Unit);release.await()}};entered.await()
        val edit=async(start=CoroutineStart.UNDISPATCHED){runCatching {vineyardWriter(sessions,gate).update(vineyardValue().copy(latitude=43.0))}}
        sessions.clearSession();sessions.createSession(1);release.complete(Unit);holder.await()
        assertIs<VineyardContextAuthorityUnavailable>(edit.await().exceptionOrNull());assertEquals(0,vineyardWriteCalls)
    }
    suspend fun vineyardEditFaultRollsBackSourceAndJournal() {activeGapSeries();vineyardFault=true;assertFailsWith<IllegalStateException>{vineyardWriter().update(vineyardValue().copy(latitude=43.0))};assertEquals(42.0,vineyardLatitude());assertFalse(gapSeries().coverageUncertain);assertEquals(1L,count())}
    suspend fun vineyardEditCancellationRollsBackSourceAndJournal() {activeGapSeries();vineyardCancel=true;assertFailsWith<CancellationException>{vineyardWriter().update(vineyardValue().copy(latitude=43.0))};assertEquals(42.0,vineyardLatitude());assertFalse(gapSeries().coverageUncertain)}
    suspend fun vineyardEditAuditFaultRollsBackEntireEdit() {activeGapSeries();boundFailureAfter="INSERT INTO risk_alert_audit";assertFailsWith<IllegalStateException>{vineyardWriter().update(vineyardValue().copy(latitude=43.0))};boundFailureAfter=null;assertEquals(42.0,vineyardLatitude());assertFalse(gapSeries().coverageUncertain)}
    suspend fun vineyardEditBackwardsClockRollsBackEntireEdit() {activeGapSeries();automationNow=1;assertFails {vineyardWriter().update(vineyardValue().copy(latitude=43.0))};assertEquals(42.0,vineyardLatitude());assertFalse(gapSeries().coverageUncertain)}
    suspend fun vineyardEditMalformedClaimBlocksRiskChangeBeforeDao() {activeGapSeries();mutate("UPDATE risk_alert_stream SET payload='malformed'");assertFails {vineyardWriter().update(vineyardValue().copy(latitude=43.0))};assertEquals(0,vineyardWriteCalls);assertEquals(42.0,vineyardLatitude())}
    suspend fun vineyardEditMetadataDoesNotReadUnrelatedClaimPayload() {activeGapSeries();mutate("UPDATE risk_alert_stream SET payload='malformed'");assertEquals(1,vineyardWriter().update(vineyardValue().copy(name="renamed")));assertEquals("renamed",vineyardState())}
    suspend fun vineyardEditOwnerTransferCallbackIsRejected() {vineyardCallback={it.execute("UPDATE vineyard SET user_id=9 WHERE vineyard_id=2")};assertFails {vineyardWriter().update(vineyardValue().copy(latitude=43.0))};assertEquals(42.0,vineyardLatitude())}
    suspend fun vineyardEditParentDeletionCallbackIsRejected() {vineyardCallback={it.execute("DELETE FROM vineyard WHERE vineyard_id=2")};assertFails {vineyardWriter().update(vineyardValue().copy(latitude=43.0))};assertEquals(42.0,vineyardLatitude())}
    suspend fun vineyardEditScopeOverflowStopsBeforeDao() {for(i in 10..137){mutate("INSERT INTO block(block_id,vineyard_id) VALUES($i,2)");mutate("INSERT INTO disease_risk_monitoring_configuration VALUES(2,$i,4,'BOTRYTIS','1970-01-01',0)")};assertFails {vineyardWriter().update(vineyardValue().copy(latitude=43.0))};assertEquals(0,vineyardWriteCalls)}
    suspend fun vineyardEditPreservesLinkedButRemovesUnlinkedEvaluation() {activeGapSeries();mutate("INSERT INTO disease_risk_evaluation(evaluation_id,vineyard_id) VALUES(99,2)");vineyardWriter().update(vineyardValue().copy(elevation=501.5));assertEquals(1L,count());assertEquals(1L,tableCount("risk_alert_receipt"))}
    suspend fun vineyardEditInstalledTriggerSharesSourceTransaction() {activeGapSeries();mutate(RiskContextCleanupTrigger.createStatement);val generation=driver.open(path).use {c ->c.prepare("SELECT generation FROM weather_source WHERE vineyard_id=2").use {check(it.step());it.getText(0)}};vineyardWriter().update(vineyardValue().copy(latitude=43.0));assertTrue(gapSeries().coverageUncertain);assertEquals(1L,count());driver.open(path).use {c ->c.prepare("SELECT generation FROM weather_source WHERE vineyard_id=2").use {check(it.step());assertNotEquals(generation,it.getText(0))}}}
    suspend fun vineyardEditInvalidCoordinateStopsBeforeDao() {assertFailsWith<IllegalArgumentException>{vineyardWriter().update(vineyardValue().copy(latitude=Double.NaN))};assertEquals(0,vineyardWriteCalls)}
    suspend fun vineyardEditNoRoomLeaseEscapes() {assertEquals(1,vineyardWriter().update(vineyardValue()));assertNull(active);assertEquals(0,readerLeases)}

    private var blockWriteCalls=0
    private var blockFault=false
    private var blockCancel=false
    private var blockCallback:suspend(RiskAlertJournalSql)->Unit={}
    private fun blockValue()=com.rncoding.testvineshield.core.domain.datamodels.BlockDomainModel(3,2,"edited",null,"Merlot","red","SO4",null,null,null,null)
    private fun blockWriter(sessions:SessionManager=sessionManager(),gate:DiseaseRiskEvaluationCoordinator=DiseaseRiskEvaluationCoordinator())=RiskBlockContextWriter(tx,sessions,automationClock,gate) {sql,b ->
        blockWriteCalls++
        // Same stage history behavior as the installed production trigger; native tests use the real trigger.
        val old=sql.statement("SELECT phenological_stage,stage_observed_on FROM block WHERE block_id=?1 AND vineyard_id=?2") {s ->s.bindLong(1,b.blockId);s.bindLong(2,b.vineyardId);if(s.step())listOf(if(s.isNull(0))null else s.getText(0),if(s.isNull(1))null else s.getText(1)) else null}
        sql.execute("UPDATE block SET name=?1,phenological_stage=?2,stage_observed_on=?3 WHERE block_id=?4 AND vineyard_id=?5",b.name,b.phenologicalStage?.dbValue,b.stageObservedOn?.toString(),b.blockId,b.vineyardId)
        val changed=sql.statement("SELECT changes()") {check(it.step());it.getLong(0).toInt()}
        if(changed==1 && b.phenologicalStage!=null && b.stageObservedOn!=null && old!=listOf(b.phenologicalStage.dbValue,b.stageObservedOn.toString())) {
            sql.execute("INSERT INTO block_stage_observation VALUES(?1,?2,?3) ON CONFLICT(block_id,observed_on) DO UPDATE SET stage=excluded.stage",b.blockId,b.stageObservedOn.toString(),b.phenologicalStage.dbValue)
        }
        blockCallback(sql)
        if(blockCancel)throw CancellationException("controlled block cancellation")
        if(blockFault)error("controlled block failure")
        changed
    }
    private fun flowering()=blockValue().copy(phenologicalStage=com.rncoding.testvineshield.core.domain.datamodels.enums.PhenologicalStage.FLOWERING,stageObservedOn=kotlinx.datetime.LocalDate(1970,1,1))
    private fun blockStage()=driver.open(path).use {c ->c.prepare("SELECT phenological_stage FROM block WHERE block_id=3").use {check(it.step());if(it.isNull(0))null else it.getText(0)}}
    suspend fun blockEditStageInvalidatesClaimsAndPending() {val service=activeGapSeries();val ticket=capture(service);assertEquals(1,blockWriter().update(flowering()));assertEquals("flowering",blockStage());assertTrue(gapSeries().coverageUncertain);assertEquals(1L,attemptCount("INVALIDATED"));assertFalse(service.commit(ticket,evaluation()));assertEquals(1L,count())}
    suspend fun blockEditMetadataKeepsClaims() {activeGapSeries();val before=tx.read {RiskInputGapStore.observe(it,1,2,3,4,type)};assertEquals(1,blockWriter().update(blockValue().copy(name="renamed",area=2.0)));assertEquals(before,tx.read {RiskInputGapStore.observe(it,1,2,3,4,type)});assertNull(blockStage())}
    suspend fun blockEditSameStageAndDateKeepsClaims() {blockWriter().update(flowering());activeGapSeries();val before=tx.read {RiskInputGapStore.observe(it,1,2,3,4,type)};blockWriter().update(flowering().copy(name="renamed"));assertEquals(before,tx.read {RiskInputGapStore.observe(it,1,2,3,4,type)});assertEquals(1L,tableCount("block_stage_observation"))}
    suspend fun blockEditDateRevisionInvalidatesClaims() {blockWriter().update(flowering());activeGapSeries();blockWriter().update(flowering().copy(stageObservedOn=kotlinx.datetime.LocalDate(1970,1,2)));assertTrue(gapSeries().coverageUncertain);assertEquals(2L,tableCount("block_stage_observation"))}
    suspend fun blockEditClearingCurrentKeepsHistoricalStage() {blockWriter().update(flowering());activeGapSeries();blockWriter().update(blockValue());assertTrue(gapSeries().coverageUncertain);assertNull(blockStage());assertEquals(1L,tableCount("block_stage_observation"))}
    suspend fun blockEditHistoricalSameDateIsAmendedAtomically() {blockWriter().update(flowering());activeGapSeries();blockWriter().update(flowering().copy(phenologicalStage=com.rncoding.testvineshield.core.domain.datamodels.enums.PhenologicalStage.HARVEST));assertTrue(gapSeries().coverageUncertain);assertEquals("harvest",blockStage());assertEquals(1L,tableCount("block_stage_observation"))}
    suspend fun blockEditUndatedLegacyStageIsNotInferred() {activeGapSeries();blockWriter().update(flowering().copy(stageObservedOn=null));assertTrue(gapSeries().coverageUncertain);assertEquals(0L,tableCount("block_stage_observation"))}
    suspend fun blockEditLoggedOutNeverCallsDao() {sessionRecord=null;assertFailsWith<BlockContextAuthorityUnavailable>{blockWriter().update(flowering())};assertEquals(0,blockWriteCalls)}
    suspend fun blockEditForeignParentReturnsNoRow() {sessionRecord=sessionRecord!!.copy(userId=9);assertEquals(0,blockWriter().update(flowering()));assertEquals(0,blockWriteCalls)}
    suspend fun blockEditMissingChildReturnsNoRow() {assertEquals(0,blockWriter().update(flowering().copy(blockId=999)));assertEquals(0,blockWriteCalls)}
    suspend fun blockEditWrongParentReturnsNoRow() {assertEquals(0,blockWriter().update(flowering().copy(vineyardId=20)));assertEquals(0,blockWriteCalls)}
    suspend fun blockEditRevokedInheritedPermitCannotRenew() {val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;sessions.clearSession();sessions.createSession(1);assertFailsWith<BlockContextAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)){blockWriter(sessions).update(flowering())}};assertEquals(0,blockWriteCalls)}
    suspend fun blockEditWrongInheritedScopeIsDenied() {val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;assertFailsWith<BlockContextAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,20)){blockWriter(sessions).update(flowering())}};assertEquals(0,blockWriteCalls)}
    suspend fun blockEditForeignIssuerIsDenied() {val permit=(sessionManager().issueOperationPermit(1) as AppResult.Success).data;assertFailsWith<BlockContextAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)){blockWriter().update(flowering())}};assertEquals(0,blockWriteCalls)}
    suspend fun blockEditQueueRetainsOriginalSession():Unit=coroutineScope {
        val sessions=sessionManager();val gate=DiseaseRiskEvaluationCoordinator();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val holder=async {gate.withExclusiveEvaluation {entered.complete(Unit);release.await()}};entered.await()
        val edit=async(start=CoroutineStart.UNDISPATCHED){runCatching {blockWriter(sessions,gate).update(flowering())}}
        sessions.clearSession();sessions.createSession(1);release.complete(Unit);holder.await()
        assertIs<BlockContextAuthorityUnavailable>(edit.await().exceptionOrNull());assertEquals(0,blockWriteCalls)
    }
    suspend fun blockEditFaultRollsBackStageHistoryAndClaims() {activeGapSeries();blockFault=true;assertFails{blockWriter().update(flowering())};assertNull(blockStage());assertEquals(0L,tableCount("block_stage_observation"));assertFalse(gapSeries().coverageUncertain)}
    suspend fun blockEditCancellationRollsBackStageHistoryAndClaims() {activeGapSeries();blockCancel=true;assertFailsWith<CancellationException>{blockWriter().update(flowering())};assertNull(blockStage());assertEquals(0L,tableCount("block_stage_observation"));assertFalse(gapSeries().coverageUncertain)}
    suspend fun blockEditAuditFaultRollsBackHistory() {activeGapSeries();boundFailureAfter="INSERT INTO risk_alert_audit";assertFails{blockWriter().update(flowering())};boundFailureAfter=null;assertNull(blockStage());assertEquals(0L,tableCount("block_stage_observation"));assertFalse(gapSeries().coverageUncertain)}
    suspend fun blockEditBackwardsClockRollsBackHistory() {activeGapSeries();automationNow=1;assertFails{blockWriter().update(flowering())};assertNull(blockStage());assertEquals(0L,tableCount("block_stage_observation"))}
    suspend fun blockEditMalformedClaimStopsBeforeDao() {activeGapSeries();mutate("UPDATE risk_alert_stream SET payload='malformed'");assertFails{blockWriter().update(flowering())};assertEquals(0,blockWriteCalls)}
    suspend fun blockEditMetadataDoesNotDecodeMalformedClaim() {activeGapSeries();mutate("UPDATE risk_alert_stream SET payload='malformed'");assertEquals(1,blockWriter().update(blockValue().copy(name="renamed")))}
    suspend fun blockEditRemovedConfigurationStillInvalidates() {activeGapSeries();mutate("DELETE FROM disease_risk_monitoring_configuration");mutate("DELETE FROM risk_alert_consent");blockWriter().update(flowering());assertTrue(gapSeries().coverageUncertain)}
    suspend fun blockEditPendingWithoutStreamIsInvalidated() {consent(true);capture(bound(sessionManager()));blockWriter().update(flowering());assertEquals(1L,attemptCount("INVALIDATED"));assertNoCompletionWrites()}
    suspend fun blockEditEmptyPlanStillRecordsStage() {mutate("DELETE FROM disease_risk_monitoring_configuration");assertEquals(1,blockWriter().update(flowering()));assertEquals("flowering",blockStage());assertEquals(1L,tableCount("block_stage_observation"));assertNoCompletionWrites()}
    suspend fun blockEditReparentCallbackIsRejected() {blockCallback={it.execute("UPDATE block SET vineyard_id=20 WHERE block_id=3")};assertFails{blockWriter().update(flowering())};assertNull(blockStage());assertEquals(0L,tableCount("block_stage_observation"))}
    suspend fun blockEditOwnerTransferCallbackIsRejected() {blockCallback={it.execute("UPDATE vineyard SET user_id=9 WHERE vineyard_id=2")};assertFails{blockWriter().update(flowering())};assertNull(blockStage())}
    suspend fun blockEditDeletionCallbackIsRejected() {blockCallback={it.execute("DELETE FROM block WHERE block_id=3")};assertFails{blockWriter().update(flowering())};assertNull(blockStage())}
    suspend fun blockEditPreservesLinkedAndSiblingEvaluations() {activeGapSeries();mutate("UPDATE disease_risk_evaluation SET block_id=3 WHERE evaluation_id=1");mutate("INSERT INTO disease_risk_evaluation(evaluation_id,vineyard_id,block_id) VALUES(98,2,3),(99,2,30)");blockWriter().update(flowering());assertEquals(2L,count());assertEquals(1L,tableCount("risk_alert_receipt"))}
    suspend fun blockEditResetsOnlyAffectedBlockState() {activeGapSeries();mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','x','{}',99),(2,30,4,'DOWNY_MILDEW_SECONDARY','v','x','{}',99)");blockWriter().update(flowering());assertEquals(1L,tableCount("disease_risk_model_state"))}
    suspend fun blockEditDoesNotDecodeSiblingHistory() {activeGapSeries();mutate("INSERT INTO block(block_id,vineyard_id) VALUES(30,2)");mutate("INSERT INTO risk_alert_stream(stream_key,owner_id,vineyard_id,block_id,disease_id,revision,assessment_key,payload) VALUES('sibling',1,2,30,4,1,'sibling-assessment','malformed')");assertEquals(1,blockWriter().update(flowering()));assertTrue(gapSeries().coverageUncertain)}
    suspend fun blockEditNoConnectionEscapes() {assertEquals(1,blockWriter().update(flowering()));assertNull(active);assertEquals(0,readerLeases)}

    private fun monitoringRepository(sessions:SessionManager,gate:DiseaseRiskEvaluationCoordinator):com.rncoding.testvineshield.core.data.disease_risk.DiseaseRiskMonitoringConfigurationRepositoryImpl {
        // Mutation calls must stay in the guarded SQL writer, never fall back to a separate DAO write.
        val dao=object:com.rncoding.testvineshield.core.data.local.database.daos.DiseaseRiskMonitoringConfigurationDao {
            override suspend fun ownsBlock(ownerId:Long,vineyardId:Long,blockId:Long):Boolean=error("unused DAO")
            override suspend fun catalogueDiseaseId(code:String):Long?=error("unused DAO")
            override fun observeConfigurationsForVineyard(vineyardId:Long):kotlinx.coroutines.flow.Flow<List<com.rncoding.testvineshield.core.data.local.database.entities.DiseaseRiskMonitoringConfigurationEntity>> = error("unused DAO")
            override suspend fun getConfiguration(vineyardId:Long,blockId:Long,diseaseId:Long,modelType:String):com.rncoding.testvineshield.core.data.local.database.entities.DiseaseRiskMonitoringConfigurationEntity?=error("unused DAO")
            override suspend fun upsertConfiguration(configuration:com.rncoding.testvineshield.core.data.local.database.entities.DiseaseRiskMonitoringConfigurationEntity):Unit=error("unused DAO")
            override suspend fun deleteConfiguration(vineyardId:Long,blockId:Long,diseaseId:Long,modelType:String):Int=error("unused DAO")
            override suspend fun deleteAssociatedModelState(vineyardId:Long,blockId:Long,diseaseId:Long,modelType:String):Unit=error("unused DAO")
            override suspend fun getEnabledConfigurationsForVineyard(vineyardId:Long):List<com.rncoding.testvineshield.core.data.local.database.entities.DiseaseRiskMonitoringConfigurationEntity> = error("unused DAO")
        }
        return com.rncoding.testvineshield.core.data.disease_risk.DiseaseRiskMonitoringConfigurationRepositoryImpl(dao,monitoringWriter(sessions,gate))
    }
    private suspend fun monitoringQueueCheck(operation:String,revoke:Boolean=true,owner:Long=1,inherited:Boolean=false,cancel:Boolean=false):Unit=coroutineScope {
        activeGapSeries();addBotrytis()
        val sessions=sessionManager();val service=bound(sessions);capture(service)
        val gate=DiseaseRiskEvaluationCoordinator();val repository=monitoringRepository(sessions,gate)
        val original=tx.read {RiskInputGapStore.observe(it,1,2,3,4,type)}
        val held=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val holder=async {gate.withExclusiveEvaluation {held.complete(Unit);release.await()}};held.await()
        val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data
        val edit=async(start=CoroutineStart.UNDISPATCHED) {
            runCatching {
                suspend fun invoke() {when(operation) {
                    "save" ->repository.saveConfiguration(monitoringConfig(false))
                    "delete" ->repository.deleteConfiguration(2,3,4,type)
                    "draft" ->repository.saveBotrytisDraft(1,2,3,kotlinx.datetime.LocalDate(1970,1,2))
                    else ->error("fixture operation")
                }}
                if(inherited)withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)){invoke()} else invoke()
            }
        }
        // A queued operation must not hold either the session guard or a Room lease.
        assertNull(active);assertEquals(0,readerLeases)
        if(revoke) {sessions.clearSession();sessions.createSession(owner)}
        if(cancel)edit.cancel(CancellationException("cancel queued monitoring edit"))
        release.complete(Unit);holder.await()
        val outcome=try {edit.await()} catch(e:CancellationException) {kotlin.Result.failure(e)}
        if(revoke || cancel) {
            assertTrue(outcome.isFailure,"Queued $operation renewed its original authority")
            if(cancel)assertIs<CancellationException>(outcome.exceptionOrNull())
            assertEquals(Pair("1970-01-01",1L),savedConfiguration())
            assertEquals(original,tx.read {RiskInputGapStore.observe(it,1,2,3,4,type)})
            assertEquals(1L,attemptCount("CAPTURED"))
            assertEquals(1L,tableCount("disease_risk_monitoring_configuration"))
        } else {
            outcome.getOrThrow()
            when(operation) {
                "save" -> {assertEquals(Pair("1970-01-01",0L),savedConfiguration());assertEquals(1L,attemptCount("INVALIDATED"));assertTrue(gapSeries().coverageUncertain)}
                "delete" -> {assertNull(savedConfiguration());assertEquals(1L,attemptCount("INVALIDATED"));assertTrue(gapSeries().coverageUncertain)}
                "draft" -> {assertEquals(2L,tableCount("disease_risk_monitoring_configuration"));assertEquals(original,tx.read {RiskInputGapStore.observe(it,1,2,3,4,type)})}
            }
        }
        assertNull(active);assertEquals(0,readerLeases)
    }
    suspend fun monitoringQueueSaveCannotRenewSameAccount()=monitoringQueueCheck("save")
    suspend fun monitoringQueueDeleteCannotRenewSameAccount()=monitoringQueueCheck("delete")
    suspend fun monitoringQueueDraftCannotRenewSameAccount()=monitoringQueueCheck("draft")
    suspend fun monitoringQueueSaveCannotAdoptDifferentAccount()=monitoringQueueCheck("save",owner=9)
    suspend fun monitoringQueueDeleteCannotAdoptDifferentAccount()=monitoringQueueCheck("delete",owner=9)
    suspend fun monitoringQueueDraftCannotAdoptDifferentAccount()=monitoringQueueCheck("draft",owner=9)
    suspend fun monitoringQueueSaveRevalidatesInheritedPermit()=monitoringQueueCheck("save",inherited=true)
    suspend fun monitoringQueueDeleteRevalidatesInheritedPermit()=monitoringQueueCheck("delete",inherited=true)
    suspend fun monitoringQueueDraftRevalidatesInheritedPermit()=monitoringQueueCheck("draft",inherited=true)
    suspend fun monitoringQueueSaveRetainsValidAuthority()=monitoringQueueCheck("save",revoke=false)
    suspend fun monitoringQueueDeleteRetainsValidAuthority()=monitoringQueueCheck("delete",revoke=false)
    suspend fun monitoringQueueDraftRetainsValidAuthority()=monitoringQueueCheck("draft",revoke=false)
    suspend fun monitoringQueueCancellationWritesNothing()=monitoringQueueCheck("save",revoke=false,cancel=true)

    private var occurrenceWriteCalls=0
    private var occurrenceFault=false
    private var occurrenceCancel=false
    private var occurrenceCallback:suspend(RiskAlertJournalSql)->Unit={}
    private fun seedEditedOccurrence(status:String="active")=mutate("INSERT INTO disease_occurrence(occurrence_id,vineyard_id,block_id,disease_id,status,observed_at,severity,created_at,updated_at,notes) VALUES(7,2,3,4,'$status','1970-01-01',50,100,100,'original')")
    private fun occurrenceScope(expected:Long=100)=OccurrenceEditScope(1,2,3,7,expected,200)
    private fun occurrenceDetails(date:kotlinx.datetime.LocalDate=kotlinx.datetime.LocalDate(1970,1,1),severity:Int=60,notes:String?="edited",expected:Long=100)=OccurrenceContextEdit.Details(occurrenceScope(expected),date,severity,notes)
    private fun occurrenceStatus(status:com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus=com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.RESOLVED)=OccurrenceContextEdit.Status(occurrenceScope(),status,if(status==com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.RESOLVED)kotlinx.datetime.LocalDate(1970,1,2) else null)
    private fun occurrenceWriter(sessions:SessionManager=sessionManager(),gate:DiseaseRiskEvaluationCoordinator=DiseaseRiskEvaluationCoordinator())=RiskOccurrenceContextWriter(tx,sessions,automationClock,gate) {sql,edit ->
        occurrenceWriteCalls++
        // Same optimistic WHERE/date constraints as the existing generated DAO. Native cases run the DAO.
        val q=edit.scope
        when(edit) {
            is OccurrenceContextEdit.Details ->sql.execute("""UPDATE disease_occurrence SET observed_at=?1,severity=?2,notes=?3,updated_at=MAX(?4,updated_at+1)
                WHERE occurrence_id=?5 AND vineyard_id=?6 AND block_id=?7 AND updated_at=?8
                AND (cured_at IS NULL OR ?1<=cured_at)""",edit.observedOn.toString(),edit.severity.toLong(),edit.notes,q.updatedAt,q.occurrenceId,q.vineyardId,q.blockId,q.expectedUpdatedAt)
            is OccurrenceContextEdit.Status ->sql.execute("""UPDATE disease_occurrence SET status=?1,cured_at=?2,updated_at=MAX(?3,updated_at+1)
                WHERE occurrence_id=?4 AND vineyard_id=?5 AND block_id=?6 AND updated_at=?7 AND status!=?1
                AND (?2 IS NULL OR ?2>=observed_at) AND (?2 IS NULL OR NOT EXISTS (
                SELECT 1 FROM occurrence_symptom_cross_ref s WHERE s.occurrence_id=disease_occurrence.occurrence_id AND s.observed_at>?2))""",edit.status.dbValue,edit.curedAt?.toString(),q.updatedAt,q.occurrenceId,q.vineyardId,q.blockId,q.expectedUpdatedAt)
        }
        val affected=sql.statement("SELECT changes()") {check(it.step());it.getLong(0).toInt()}
        occurrenceCallback(sql)
        if(occurrenceCancel)throw CancellationException("controlled occurrence cancellation")
        if(occurrenceFault)error("controlled occurrence failure")
        affected
    }
    private fun occurrenceRow()=driver.open(path).use {c ->c.prepare("SELECT status,observed_at,severity,updated_at,notes FROM disease_occurrence WHERE occurrence_id=7").use {s ->check(s.step());listOf(s.getText(0),s.getText(1),s.getLong(2).toString(),s.getLong(3).toString(),if(s.isNull(4))null else s.getText(4))}}
    private suspend fun occurrenceSeries()=tx.read {RiskInputGapStore.observe(it,1,2,3,4,type)}
    suspend fun occurrenceEditSeverityInvalidatesClaimAndPending() {seedEditedOccurrence();val service=activeGapSeries();val ticket=capture(service);assertEquals(1,occurrenceWriter().update(occurrenceDetails()));assertEquals("60",occurrenceRow()[2]);assertTrue(gapSeries().coverageUncertain);assertEquals(1L,attemptCount("INVALIDATED"));assertFalse(service.commit(ticket,evaluation()));assertEquals(1L,count())}
    suspend fun occurrenceEditDateInvalidates() {seedEditedOccurrence();activeGapSeries();occurrenceWriter().update(occurrenceDetails(kotlinx.datetime.LocalDate(1970,1,2)));assertTrue(gapSeries().coverageUncertain)}
    suspend fun occurrenceEditResolutionInvalidates() {seedEditedOccurrence();activeGapSeries();occurrenceWriter().update(occurrenceStatus());assertEquals("resolved",occurrenceRow()[0]);assertTrue(gapSeries().coverageUncertain)}
    suspend fun occurrenceEditMonitoringInvalidatesActiveInput() {seedEditedOccurrence();activeGapSeries();occurrenceWriter().update(occurrenceStatus(com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.MONITORING));assertTrue(gapSeries().coverageUncertain)}
    suspend fun occurrenceEditReactivationInvalidates() {seedEditedOccurrence("resolved");activeGapSeries();occurrenceWriter().update(occurrenceStatus(com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.ACTIVE));assertTrue(gapSeries().coverageUncertain)}
    suspend fun occurrenceEditNotesOnlyPreservesClaims() {seedEditedOccurrence();activeGapSeries();val before=occurrenceSeries();occurrenceWriter().update(occurrenceDetails(severity=50,notes="notes only"));assertEquals("notes only",occurrenceRow()[4]);assertEquals("200",occurrenceRow()[3]);assertEquals(before,occurrenceSeries())}
    suspend fun occurrenceEditInactiveDetailsPreservesClaims() {seedEditedOccurrence("resolved");activeGapSeries();val before=occurrenceSeries();occurrenceWriter().update(occurrenceDetails());assertEquals(before,occurrenceSeries());assertEquals("60",occurrenceRow()[2])}
    suspend fun occurrenceEditInactiveStatusPreservesClaims() {seedEditedOccurrence("resolved");activeGapSeries();val before=occurrenceSeries();occurrenceWriter().update(occurrenceStatus(com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.MONITORING));assertEquals(before,occurrenceSeries())}
    suspend fun occurrenceEditSameStatusReturnsNoRow() {seedEditedOccurrence();activeGapSeries();val before=occurrenceSeries();assertEquals(0,occurrenceWriter().update(occurrenceStatus(com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.ACTIVE)));assertEquals("100",occurrenceRow()[3]);assertEquals(before,occurrenceSeries())}
    suspend fun occurrenceEditStaleRevisionStopsBeforeDao() {seedEditedOccurrence();activeGapSeries();mutate("UPDATE risk_alert_stream SET payload='malformed'");assertEquals(0,occurrenceWriter().update(occurrenceDetails(expected=99)));assertEquals(0,occurrenceWriteCalls);assertEquals("50",occurrenceRow()[2])}
    suspend fun occurrenceEditMissingRowReturnsNoRow() {assertEquals(0,occurrenceWriter().update(occurrenceDetails()));assertEquals(0,occurrenceWriteCalls)}
    suspend fun occurrenceEditWrongParentReturnsNoRow() {seedEditedOccurrence();assertEquals(0,occurrenceWriter().update(occurrenceDetails().copy(scope=occurrenceScope().copy(blockId=30))));assertEquals(0,occurrenceWriteCalls)}
    suspend fun occurrenceEditForeignParentReturnsNoRow() {seedEditedOccurrence();mutate("UPDATE vineyard SET user_id=9 WHERE vineyard_id=2");assertEquals(0,occurrenceWriter().update(occurrenceDetails()));assertEquals(0,occurrenceWriteCalls)}
    suspend fun occurrenceEditWrongActiveOwnerIsDenied() {seedEditedOccurrence();sessionRecord=sessionRecord!!.copy(userId=9);assertFailsWith<OccurrenceContextAuthorityUnavailable>{occurrenceWriter().update(occurrenceDetails())};assertEquals(0,occurrenceWriteCalls)}
    suspend fun occurrenceEditLoggedOutIsDenied() {seedEditedOccurrence();sessionRecord=null;assertFailsWith<OccurrenceContextAuthorityUnavailable>{occurrenceWriter().update(occurrenceDetails())};assertEquals(0,occurrenceWriteCalls)}
    suspend fun occurrenceEditRevokedInheritedPermitCannotRenew() {seedEditedOccurrence();val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;sessions.clearSession();sessions.createSession(1);assertFailsWith<OccurrenceContextAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)){occurrenceWriter(sessions).update(occurrenceDetails())}};assertEquals(0,occurrenceWriteCalls)}
    suspend fun occurrenceEditWrongInheritedVineyardIsDenied() {seedEditedOccurrence();val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;assertFailsWith<OccurrenceContextAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,20)){occurrenceWriter(sessions).update(occurrenceDetails())}};assertEquals(0,occurrenceWriteCalls)}
    suspend fun occurrenceEditForeignIssuerIsDenied() {seedEditedOccurrence();val permit=(sessionManager().issueOperationPermit(1) as AppResult.Success).data;assertFailsWith<OccurrenceContextAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)){occurrenceWriter().update(occurrenceDetails())}};assertEquals(0,occurrenceWriteCalls)}
    suspend fun occurrenceEditQueueRetainsOriginalSession():Unit=coroutineScope {
        seedEditedOccurrence();val sessions=sessionManager();val gate=DiseaseRiskEvaluationCoordinator();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val holder=async {gate.withExclusiveEvaluation {entered.complete(Unit);release.await()}};entered.await()
        val edit=async(start=CoroutineStart.UNDISPATCHED){runCatching {occurrenceWriter(sessions,gate).update(occurrenceDetails())}}
        assertNull(active);assertEquals(0,readerLeases);sessions.clearSession();sessions.createSession(1);release.complete(Unit);holder.await()
        assertIs<OccurrenceContextAuthorityUnavailable>(edit.await().exceptionOrNull());assertEquals(0,occurrenceWriteCalls)
    }
    suspend fun occurrenceEditFaultRollsBackAllChanges() {seedEditedOccurrence();activeGapSeries();occurrenceFault=true;assertFails{occurrenceWriter().update(occurrenceDetails())};assertEquals("50",occurrenceRow()[2]);assertFalse(gapSeries().coverageUncertain)}
    suspend fun occurrenceEditCancellationRollsBackAllChanges() {seedEditedOccurrence();activeGapSeries();occurrenceCancel=true;assertFailsWith<CancellationException>{occurrenceWriter().update(occurrenceDetails())};assertEquals("50",occurrenceRow()[2]);assertFalse(gapSeries().coverageUncertain)}
    suspend fun occurrenceEditAuditFaultRollsBackSource() {seedEditedOccurrence();activeGapSeries();boundFailureAfter="INSERT INTO risk_alert_audit";assertFails{occurrenceWriter().update(occurrenceDetails())};boundFailureAfter=null;assertEquals("50",occurrenceRow()[2]);assertFalse(gapSeries().coverageUncertain)}
    suspend fun occurrenceEditClockRollbackRollsBackSource() {seedEditedOccurrence();activeGapSeries();automationNow=1;assertFails{occurrenceWriter().update(occurrenceDetails())};assertEquals("50",occurrenceRow()[2]);assertFalse(gapSeries().coverageUncertain)}
    suspend fun occurrenceEditMalformedAffectedHistoryStopsBeforeDao() {seedEditedOccurrence();activeGapSeries();mutate("UPDATE risk_alert_stream SET payload='malformed'");assertFails{occurrenceWriter().update(occurrenceDetails())};assertEquals(0,occurrenceWriteCalls)}
    suspend fun occurrenceEditNotesDoesNotDecodeMalformedHistory() {seedEditedOccurrence();activeGapSeries();mutate("UPDATE risk_alert_stream SET payload='malformed'");assertEquals(1,occurrenceWriter().update(occurrenceDetails(severity=50)))}
    suspend fun occurrenceEditRemovedConfigurationStillInvalidates() {seedEditedOccurrence();activeGapSeries();mutate("DELETE FROM disease_risk_monitoring_configuration");mutate("DELETE FROM risk_alert_consent");occurrenceWriter().update(occurrenceDetails());assertTrue(gapSeries().coverageUncertain)}
    suspend fun occurrenceEditPendingWithoutStreamIsInvalidated() {seedEditedOccurrence();consent(true);capture(bound(sessionManager()));occurrenceWriter().update(occurrenceDetails());assertEquals(1L,attemptCount("INVALIDATED"));assertNoCompletionWrites()}
    suspend fun occurrenceEditEmptyRiskPlanStillUpdates() {seedEditedOccurrence();mutate("DELETE FROM disease_risk_monitoring_configuration");assertEquals(1,occurrenceWriter().update(occurrenceDetails()));assertEquals("60",occurrenceRow()[2]);assertNoCompletionWrites()}
    suspend fun occurrenceEditDoesNotDecodeOtherDiseaseHistory() {seedEditedOccurrence();activeGapSeries();mutate("INSERT INTO disease(disease_id,is_predefined,code) VALUES(5,1,'grape_botrytis')");mutate("INSERT INTO risk_alert_stream(stream_key,owner_id,vineyard_id,block_id,disease_id,revision,assessment_key,payload) VALUES('other',9,2,3,5,1,'other','malformed')");assertEquals(1,occurrenceWriter().update(occurrenceDetails()));assertTrue(gapSeries().coverageUncertain)}
    suspend fun occurrenceEditResetsOnlyAffectedDiseaseState() {seedEditedOccurrence();activeGapSeries();mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','x','{}',99),(2,3,5,'BOTRYTIS','v','x','{}',99)");occurrenceWriter().update(occurrenceDetails());assertEquals(1L,tableCount("disease_risk_model_state"))}
    suspend fun occurrenceEditRetainsLinkedAndUnrelatedEvaluations() {seedEditedOccurrence();activeGapSeries();mutate("UPDATE disease_risk_evaluation SET block_id=3,disease_id=4");mutate("INSERT INTO disease_risk_evaluation(evaluation_id,vineyard_id,block_id,disease_id) VALUES(98,2,3,4),(99,2,3,5)");occurrenceWriter().update(occurrenceDetails());assertEquals(2L,count());assertEquals(1L,tableCount("risk_alert_receipt"))}
    suspend fun occurrenceEditResolutionBeforeObservationReturnsNoRow() {seedEditedOccurrence();activeGapSeries();val before=occurrenceSeries();assertEquals(0,occurrenceWriter().update(occurrenceStatus().copy(curedAt=kotlinx.datetime.LocalDate(1969,12,31))));assertEquals(before,occurrenceSeries());assertEquals("active",occurrenceRow()[0])}
    suspend fun occurrenceEditResolutionBeforeSightingReturnsNoRow() {seedEditedOccurrence();activeGapSeries();mutate("INSERT INTO occurrence_symptom_cross_ref(occurrence_id,symptom_id,observed_at) VALUES(7,999,'1970-01-03')");assertEquals(0,occurrenceWriter().update(occurrenceStatus()));assertEquals("active",occurrenceRow()[0])}
    suspend fun occurrenceEditDetailsAfterResolutionReturnsNoRow() {seedEditedOccurrence("resolved");mutate("UPDATE disease_occurrence SET cured_at='1970-01-02' WHERE occurrence_id=7");assertEquals(0,occurrenceWriter().update(occurrenceDetails(kotlinx.datetime.LocalDate(1970,1,3))));assertEquals("100",occurrenceRow()[3])}
    suspend fun occurrenceEditReparentCallbackIsRejected() {seedEditedOccurrence();occurrenceCallback={it.execute("UPDATE disease_occurrence SET block_id=30 WHERE occurrence_id=7")};assertFails{occurrenceWriter().update(occurrenceDetails())};assertEquals("50",occurrenceRow()[2])}
    suspend fun occurrenceEditDiseaseTransferCallbackIsRejected() {seedEditedOccurrence();mutate("INSERT INTO disease(disease_id,is_predefined,code) VALUES(5,1,'grape_botrytis')");occurrenceCallback={it.execute("UPDATE disease_occurrence SET disease_id=5 WHERE occurrence_id=7")};assertFails{occurrenceWriter().update(occurrenceDetails())};assertEquals("50",occurrenceRow()[2])}
    suspend fun occurrenceEditRevisionOverflowStopsBeforeDao() {seedEditedOccurrence();mutate("UPDATE disease_occurrence SET updated_at=9223372036854775807 WHERE occurrence_id=7");assertFails{occurrenceWriter().update(occurrenceDetails(expected=Long.MAX_VALUE))};assertEquals(0,occurrenceWriteCalls)}
    suspend fun occurrenceEditNoLeaseEscapes() {seedEditedOccurrence();assertEquals(1,occurrenceWriter().update(occurrenceDetails()));assertNull(active);assertEquals(0,readerLeases)}

    suspend fun occurrenceEditUnassignedRowIsRejected() {
        seedEditedOccurrence();mutate("UPDATE disease_occurrence SET block_id=NULL WHERE occurrence_id=7")
        activeGapSeries();val before=occurrenceSeries()
        assertEquals(0,occurrenceWriter().update(occurrenceDetails(severity=50,notes="must not save")))
        assertEquals(0,occurrenceWriteCalls);assertEquals("original",occurrenceRow()[4]);assertEquals(before,occurrenceSeries())
    }
    suspend fun occurrenceEditExplicitFixtureAssignmentAllowsMetadata() {
        seedEditedOccurrence();mutate("UPDATE disease_occurrence SET block_id=NULL WHERE occurrence_id=7")
        assertEquals(0,occurrenceWriter().update(occurrenceDetails(severity=50)))
        mutate("UPDATE disease_occurrence SET block_id=3 WHERE occurrence_id=7")
        activeGapSeries();val before=occurrenceSeries()
        assertEquals(1,occurrenceWriter().update(occurrenceDetails(severity=50,notes="assigned fixture")))
        assertEquals(1,occurrenceWriteCalls);assertEquals("assigned fixture",occurrenceRow()[4]);assertEquals(before,occurrenceSeries())
    }

    private var creationCalls=0
    private var creationFault=false
    private var creationCancel=false
    private var creationNull=false
    private var creationOverride:Long?=null
    private var creationCallback:suspend(RiskAlertJournalSql,Long)->Unit={_,_->}
    private fun creationValue()=com.rncoding.testvineshield.core.domain.datamodels.DiseaseOccurrenceDomainModel(0,4,2,3,kotlinx.datetime.LocalDate(1970,1,1),50,com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.ACTIVE,null,100,100,"created")
    private fun creationWriter(sessions:SessionManager=sessionManager(),gate:DiseaseRiskEvaluationCoordinator=DiseaseRiskEvaluationCoordinator())=RiskOccurrenceCreationWriter(tx,sessions,automationClock,gate) {sql,_,v ->
        creationCalls++
        sql.execute("""INSERT INTO disease_occurrence(disease_id,vineyard_id,block_id,observed_at,severity,status,cured_at,created_at,updated_at,notes)
            VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10)""",v.diseaseId,v.vineyardId,v.blockId,v.observedAt.toString(),v.severity.toLong(),v.status.dbValue,v.curedAt?.toString(),v.createdAt,v.updatedAt,v.notes)
        val id=sql.statement("SELECT last_insert_rowid()") {check(it.step());it.getLong(0)}
        creationCallback(sql,id)
        if(creationCancel)throw CancellationException("controlled insertion cancellation")
        if(creationFault)error("controlled insertion failure")
        if(creationNull)null else creationOverride ?: id
    }
    suspend fun occurrenceCreateActiveInvalidatesClaimsAndPending() {val service=activeGapSeries();val ticket=capture(service);val id=assertNotNull(creationWriter().create(1,creationValue()));assertTrue(id>0);assertEquals(1L,tableCount("disease_occurrence"));assertTrue(gapSeries().coverageUncertain);assertEquals(1L,attemptCount("INVALIDATED"));assertFalse(service.commit(ticket,evaluation()));assertEquals(1L,count())}
    suspend fun occurrenceCreateInactivePreservesClaims() {activeGapSeries();val before=occurrenceSeries();assertNotNull(creationWriter().create(1,creationValue().copy(status=com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.MONITORING)));assertEquals(before,occurrenceSeries());assertEquals(1L,tableCount("disease_occurrence"))}
    suspend fun occurrenceCreateResolvedPreservesClaims() {activeGapSeries();val before=occurrenceSeries();assertNotNull(creationWriter().create(1,creationValue().copy(status=com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.RESOLVED,curedAt=kotlinx.datetime.LocalDate(1970,1,2))));assertEquals(before,occurrenceSeries())}
    suspend fun occurrenceCreateMissingBlockReturnsUnavailable() {assertNull(creationWriter().create(1,creationValue().copy(blockId=999)));assertEquals(0,creationCalls)}
    suspend fun occurrenceCreateNullBlockDoesNotInsert() {assertNull(creationWriter().create(1,creationValue().copy(blockId=null)));assertEquals(0,creationCalls)}
    suspend fun occurrenceCreateForeignParentReturnsUnavailable() {assertNull(creationWriter().create(1,creationValue().copy(vineyardId=20)));assertEquals(0,creationCalls)}
    suspend fun occurrenceCreateMissingDiseaseReturnsUnavailable() {assertNull(creationWriter().create(1,creationValue().copy(diseaseId=999)));assertEquals(0,creationCalls)}
    suspend fun occurrenceCreateForeignPrivateDiseaseIsUnavailable() {mutate("INSERT INTO workspace VALUES(9,9)");mutate("UPDATE disease SET is_predefined=0,workspace_id=9 WHERE disease_id=4");assertNull(creationWriter().create(1,creationValue()));assertEquals(0,creationCalls)}
    suspend fun occurrenceCreateOwnedPrivateDiseaseIsAvailable() {mutate("INSERT INTO workspace VALUES(8,1)");mutate("UPDATE disease SET is_predefined=0,workspace_id=8 WHERE disease_id=4");assertNotNull(creationWriter().create(1,creationValue()));assertEquals(1,creationCalls)}
    suspend fun occurrenceCreateLoggedOutIsDenied() {sessionRecord=null;assertFailsWith<OccurrenceContextAuthorityUnavailable>{creationWriter().create(1,creationValue())};assertEquals(0,creationCalls)}
    suspend fun occurrenceCreateWrongOwnerIsDenied() {assertFailsWith<OccurrenceContextAuthorityUnavailable>{creationWriter().create(9,creationValue())};assertEquals(0,creationCalls)}
    suspend fun occurrenceCreateRevokedInheritedPermitCannotRenew() {val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;sessions.clearSession();sessions.createSession(1);assertFailsWith<OccurrenceContextAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)){creationWriter(sessions).create(1,creationValue())}};assertEquals(0,creationCalls)}
    suspend fun occurrenceCreateWrongInheritedVineyardIsDenied() {val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;assertFailsWith<OccurrenceContextAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,20)){creationWriter(sessions).create(1,creationValue())}};assertEquals(0,creationCalls)}
    suspend fun occurrenceCreateForeignIssuerIsDenied() {val permit=(sessionManager().issueOperationPermit(1) as AppResult.Success).data;assertFailsWith<OccurrenceContextAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)){creationWriter().create(1,creationValue())}};assertEquals(0,creationCalls)}
    suspend fun occurrenceCreateQueuedReloginCannotRenew():Unit=coroutineScope {
        val sessions=sessionManager();val gate=DiseaseRiskEvaluationCoordinator();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val holder=async {gate.withExclusiveEvaluation {entered.complete(Unit);release.await()}};entered.await()
        val action=async(start=CoroutineStart.UNDISPATCHED){runCatching {creationWriter(sessions,gate).create(1,creationValue())}}
        assertNull(active);assertEquals(0,readerLeases);sessions.clearSession();sessions.createSession(1);release.complete(Unit);holder.await()
        assertIs<OccurrenceContextAuthorityUnavailable>(action.await().exceptionOrNull());assertEquals(0,creationCalls)
    }
    suspend fun occurrenceCreateFaultRollsBackInsertion() {activeGapSeries();creationFault=true;assertFails{creationWriter().create(1,creationValue())};assertEquals(0L,tableCount("disease_occurrence"));assertFalse(gapSeries().coverageUncertain)}
    suspend fun occurrenceCreateCancellationRollsBackInsertion() {activeGapSeries();creationCancel=true;assertFailsWith<CancellationException>{creationWriter().create(1,creationValue())};assertEquals(0L,tableCount("disease_occurrence"));assertFalse(gapSeries().coverageUncertain)}
    suspend fun occurrenceCreateAuditFaultRollsBackInsertion() {activeGapSeries();boundFailureAfter="INSERT INTO risk_alert_audit";assertFails{creationWriter().create(1,creationValue())};boundFailureAfter=null;assertEquals(0L,tableCount("disease_occurrence"));assertFalse(gapSeries().coverageUncertain)}
    suspend fun occurrenceCreateClockRollbackStopsInsertion() {activeGapSeries();automationNow=1;assertFails{creationWriter().create(1,creationValue())};assertEquals(0L,tableCount("disease_occurrence"));assertFalse(gapSeries().coverageUncertain)}
    suspend fun occurrenceCreateMalformedAffectedClaimStopsBeforeDao() {activeGapSeries();mutate("UPDATE risk_alert_stream SET payload='malformed'");assertFails{creationWriter().create(1,creationValue())};assertEquals(0,creationCalls)}
    suspend fun occurrenceCreateInactiveDoesNotDecodeMalformedClaim() {activeGapSeries();mutate("UPDATE risk_alert_stream SET payload='malformed'");assertNotNull(creationWriter().create(1,creationValue().copy(status=com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.MONITORING)))}
    suspend fun occurrenceCreateRemovedConfigurationStillInvalidates() {activeGapSeries();mutate("DELETE FROM disease_risk_monitoring_configuration");mutate("DELETE FROM risk_alert_consent");assertNotNull(creationWriter().create(1,creationValue()));assertTrue(gapSeries().coverageUncertain)}
    suspend fun occurrenceCreatePendingWithoutStreamIsInvalidated() {consent(true);capture(bound(sessionManager()));assertNotNull(creationWriter().create(1,creationValue()));assertEquals(1L,attemptCount("INVALIDATED"));assertNoCompletionWrites()}
    suspend fun occurrenceCreateEmptyPlanStillInserts() {mutate("DELETE FROM disease_risk_monitoring_configuration");assertNotNull(creationWriter().create(1,creationValue()));assertEquals(1L,tableCount("disease_occurrence"));assertNoCompletionWrites()}
    suspend fun occurrenceCreatePreservesLinkedAndOtherDiseaseHistory() {activeGapSeries();mutate("UPDATE disease_risk_evaluation SET block_id=3,disease_id=4");mutate("INSERT INTO disease_risk_evaluation(evaluation_id,vineyard_id,block_id,disease_id) VALUES(98,2,3,4),(99,2,3,5)");assertNotNull(creationWriter().create(1,creationValue()));assertEquals(2L,count());assertEquals(1L,tableCount("risk_alert_receipt"))}
    suspend fun occurrenceCreateResetsOnlyAffectedDiseaseState() {activeGapSeries();mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','x','{}',99),(2,3,5,'BOTRYTIS','v','x','{}',99)");assertNotNull(creationWriter().create(1,creationValue()));assertEquals(1L,tableCount("disease_risk_model_state"))}
    suspend fun occurrenceCreateOtherDiseasePayloadDoesNotBlock() {activeGapSeries();mutate("INSERT INTO risk_alert_stream(stream_key,owner_id,vineyard_id,block_id,disease_id,revision,assessment_key,payload) VALUES('other',9,2,3,5,1,'other','malformed')");assertNotNull(creationWriter().create(1,creationValue()));assertTrue(gapSeries().coverageUncertain)}
    suspend fun occurrenceCreateReturnedOldIdentityRollsBack() {seedEditedOccurrence();creationOverride=7;assertFails{creationWriter().create(1,creationValue())};assertEquals(1L,tableCount("disease_occurrence"))}
    suspend fun occurrenceCreateReturnedNullRollsBack() {creationNull=true;assertFails{creationWriter().create(1,creationValue())};assertEquals(0L,tableCount("disease_occurrence"))}
    suspend fun occurrenceCreateWrongFieldsCallbackRollsBack() {creationCallback={sql,id ->sql.execute("UPDATE disease_occurrence SET notes='unexpected' WHERE occurrence_id=?1",id)};assertFails{creationWriter().create(1,creationValue())};assertEquals(0L,tableCount("disease_occurrence"))}
    suspend fun occurrenceCreateOwnerTransferCallbackRollsBack() {creationCallback={sql,_->sql.execute("UPDATE vineyard SET user_id=9 WHERE vineyard_id=2")};assertFails{creationWriter().create(1,creationValue())};assertEquals(0L,tableCount("disease_occurrence"))}
    suspend fun occurrenceCreateExplicitIdentityIsRejected() {assertFailsWith<IllegalArgumentException>{creationWriter().create(1,creationValue().copy(occurrenceId=7))};assertEquals(0,creationCalls)}
    suspend fun occurrenceCreateUnicodeAndNullMetadataSurvive() {val first=assertNotNull(creationWriter().create(1,creationValue().copy(notes="Лоза\u0000🍇")));val second=assertNotNull(creationWriter().create(1,creationValue().copy(notes=null)));assertTrue(second>first);assertEquals(2L,tableCount("disease_occurrence"))}
    suspend fun occurrenceCreateNoLeaseEscapes() {assertNotNull(creationWriter().create(1,creationValue()));assertNull(active);assertEquals(0,readerLeases)}


    private var symptomCalls=0
    private fun seedSymptomParent(status:String="active") {
        seedEditedOccurrence(status)
        mutate("INSERT INTO symptom(symptom_id,code,name,plant_part,phenological_stage,is_predefined) VALUES(8,'oil','Oil spot','Leaf','LEAF_DEVELOPMENT',1)")
    }
    private fun symptomScope()=SymptomEditScope(1,2,3,7,100)
    private fun symptomWriter(sessions:SessionManager=sessionManager(),gate:DiseaseRiskEvaluationCoordinator=DiseaseRiskEvaluationCoordinator())=
        RiskSymptomContextWriter(tx,sessions,automationClock,gate)
    private suspend fun symptomChange(writer:SymptomContextWrites=symptomWriter(),scope:SymptomEditScope=symptomScope(),
        action:suspend(RiskAlertJournalSql)->Boolean={sql ->
            sql.execute("INSERT INTO occurrence_symptom_cross_ref(occurrence_id,symptom_id,observed_at,severity,notes) VALUES(7,8,'1970-01-01','','observed')");true
        }):Boolean=writer.write(scope) {symptomCalls++;action(checkNotNull(active))}
    private fun seedRecordedSymptom()=mutate("INSERT INTO occurrence_symptom_cross_ref(occurrence_id,symptom_id,observed_at,severity,notes) VALUES(7,8,'1970-01-01','','original')")
    suspend fun symptomInsertInvalidatesClaimAndPending() {seedSymptomParent();val service=activeGapSeries();val ticket=capture(service);assertTrue(symptomChange());assertTrue(gapSeries().coverageUncertain);assertEquals(1L,attemptCount("INVALIDATED"));assertFalse(service.commit(ticket,evaluation()));assertEquals(1L,tableCount("occurrence_symptom_cross_ref"))}
    suspend fun symptomNotesEditInvalidatesClaim() {seedSymptomParent();seedRecordedSymptom();activeGapSeries();assertTrue(symptomChange {it.execute("UPDATE occurrence_symptom_cross_ref SET notes='edited'");true});assertTrue(gapSeries().coverageUncertain)}
    suspend fun symptomDateEditInvalidatesClaim() {seedSymptomParent();seedRecordedSymptom();activeGapSeries();assertTrue(symptomChange {it.execute("UPDATE occurrence_symptom_cross_ref SET observed_at='1970-01-02'");true});assertTrue(gapSeries().coverageUncertain)}
    suspend fun symptomRemovalInvalidatesClaim() {seedSymptomParent();seedRecordedSymptom();activeGapSeries();assertTrue(symptomChange {it.execute("DELETE FROM occurrence_symptom_cross_ref");true});assertTrue(gapSeries().coverageUncertain)}
    suspend fun symptomNoOpPreservesClaimAndState() {seedSymptomParent();seedRecordedSymptom();activeGapSeries();mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','x','{}',99)");val before=occurrenceSeries();assertTrue(symptomChange {it.execute("UPDATE occurrence_symptom_cross_ref SET notes='original'");true});assertEquals(before,occurrenceSeries());assertEquals(1L,tableCount("disease_risk_model_state"))}
    suspend fun symptomRejectedWritePreservesClaim() {seedSymptomParent();activeGapSeries();val before=occurrenceSeries();assertFalse(symptomChange {false});assertEquals(before,occurrenceSeries())}
    suspend fun symptomFalseResultAfterMutationRollsBack() {seedSymptomParent();activeGapSeries();assertFails{symptomChange {it.execute("INSERT INTO occurrence_symptom_cross_ref VALUES(7,8,'1970-01-01','','bad')");false}};assertEquals(0L,tableCount("occurrence_symptom_cross_ref"));assertFalse(gapSeries().coverageUncertain)}
    suspend fun symptomInactivePreservesMalformedHistory() {seedSymptomParent("monitoring");activeGapSeries();mutate("UPDATE risk_alert_stream SET payload='malformed'");assertTrue(symptomChange());assertEquals(1L,tableCount("occurrence_symptom_cross_ref"))}
    suspend fun symptomResolvedPreservesClaim() {seedSymptomParent("resolved");activeGapSeries();val before=occurrenceSeries();assertTrue(symptomChange());assertEquals(before,occurrenceSeries())}
    suspend fun symptomOlderActivePreservesClaim() {seedSymptomParent();mutate("INSERT INTO disease_occurrence(occurrence_id,vineyard_id,block_id,disease_id,status,observed_at,severity,created_at,updated_at) VALUES(9,2,3,4,'active','1970-01-02',50,100,100)");activeGapSeries();val before=occurrenceSeries();assertTrue(symptomChange());assertEquals(before,occurrenceSeries())}
    suspend fun symptomStaleDraftStopsBeforeHistory() {seedSymptomParent();activeGapSeries();mutate("UPDATE risk_alert_stream SET payload='malformed'");assertFalse(symptomChange(scope=symptomScope().copy(expectedUpdatedAt=99)));assertEquals(0,symptomCalls)}
    suspend fun symptomMissingParentDoesNotCallDao() {assertFalse(symptomChange());assertEquals(0,symptomCalls)}
    suspend fun symptomUnassignedParentDoesNotCallDao() {seedSymptomParent();mutate("UPDATE disease_occurrence SET block_id=NULL");assertFalse(symptomChange());assertEquals(0,symptomCalls)}
    suspend fun symptomForeignParentDoesNotCallDao() {seedSymptomParent();mutate("UPDATE vineyard SET user_id=9 WHERE vineyard_id=2");assertFalse(symptomChange());assertEquals(0,symptomCalls)}
    suspend fun symptomPrivateForeignDiseaseDoesNotCallDao() {seedSymptomParent();mutate("INSERT INTO workspace VALUES(9,9)");mutate("UPDATE disease SET is_predefined=0,workspace_id=9");assertFalse(symptomChange());assertEquals(0,symptomCalls)}
    suspend fun symptomPrivateOwnedDiseaseUsesSameProtocol() {seedSymptomParent();mutate("INSERT INTO workspace VALUES(8,1)");mutate("UPDATE disease SET is_predefined=0,workspace_id=8");activeGapSeries();assertTrue(symptomChange());assertTrue(gapSeries().coverageUncertain)}
    suspend fun symptomMissingSessionDeniesWrite() {seedSymptomParent();sessionRecord=null;assertFailsWith<OccurrenceContextAuthorityUnavailable>{symptomChange()};assertEquals(0,symptomCalls)}
    suspend fun symptomWrongOwnerDeniesWrite() {seedSymptomParent();assertFailsWith<OccurrenceContextAuthorityUnavailable>{symptomChange(scope=symptomScope().copy(ownerId=9))};assertEquals(0,symptomCalls)}
    suspend fun symptomInheritedRevokedPermitCannotRenew() {seedSymptomParent();val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;sessions.clearSession();sessions.createSession(1);assertFailsWith<OccurrenceContextAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,2)){symptomChange(symptomWriter(sessions))}};assertEquals(0,symptomCalls)}
    suspend fun symptomInheritedWrongVineyardDenied() {seedSymptomParent();val sessions=sessionManager();val permit=(sessions.issueOperationPermit(1) as AppResult.Success).data;assertFailsWith<OccurrenceContextAuthorityUnavailable>{withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,20)){symptomChange(symptomWriter(sessions))}};assertEquals(0,symptomCalls)}
    suspend fun symptomQueuedReloginCannotRenew()=coroutineScope {
        seedSymptomParent();val sessions=sessionManager();val gate=DiseaseRiskEvaluationCoordinator();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val holder=async {gate.withExclusiveEvaluation {entered.complete(Unit);release.await()}};entered.await()
        val action=async(start=CoroutineStart.UNDISPATCHED){runCatching {symptomChange(symptomWriter(sessions,gate))}}
        try {withTimeout(5000){sessions.clearSession();sessions.createSession(1)}} finally {release.complete(Unit)}
        holder.await();assertIs<OccurrenceContextAuthorityUnavailable>(action.await().exceptionOrNull());assertEquals(0,symptomCalls);assertNull(active)
    }
    suspend fun symptomCallbackFailureRollsBack() {seedSymptomParent();activeGapSeries();assertFails{symptomChange {it.execute("INSERT INTO occurrence_symptom_cross_ref VALUES(7,8,'1970-01-01','','bad')");error("controlled failure")}};assertEquals(0L,tableCount("occurrence_symptom_cross_ref"));assertFalse(gapSeries().coverageUncertain)}
    suspend fun symptomCancellationRollsBack() {seedSymptomParent();activeGapSeries();assertFailsWith<CancellationException>{symptomChange {it.execute("INSERT INTO occurrence_symptom_cross_ref VALUES(7,8,'1970-01-01','','bad')");throw CancellationException("cancelled")}};assertEquals(0L,tableCount("occurrence_symptom_cross_ref"));assertFalse(gapSeries().coverageUncertain);assertNull(active)}
    suspend fun symptomAuditFailureRollsBack() {seedSymptomParent();activeGapSeries();boundFailureAfter="INSERT INTO risk_alert_audit";assertFails{symptomChange()};boundFailureAfter=null;assertEquals(0L,tableCount("occurrence_symptom_cross_ref"));assertFalse(gapSeries().coverageUncertain)}
    suspend fun symptomClockRollbackRollsBack() {seedSymptomParent();activeGapSeries();automationNow=1;assertFails{symptomChange()};assertEquals(0L,tableCount("occurrence_symptom_cross_ref"));assertFalse(gapSeries().coverageUncertain)}
    suspend fun symptomParentMutationIsRejected() {seedSymptomParent();assertFails{symptomChange {it.execute("UPDATE disease_occurrence SET status='resolved' WHERE occurrence_id=7");true}};assertEquals("active",occurrenceRow()[0])}
    suspend fun symptomOwnerTransferIsRejected() {seedSymptomParent();assertFails{symptomChange {it.execute("UPDATE vineyard SET user_id=9 WHERE vineyard_id=2");true}};assertEquals(1L,driver.open(path).use {c ->c.prepare("SELECT user_id FROM vineyard WHERE vineyard_id=2").use {check(it.step());it.getLong(0)}})}
    suspend fun symptomRemovedConfigurationStillInvalidates() {seedSymptomParent();activeGapSeries();mutate("DELETE FROM disease_risk_monitoring_configuration");mutate("DELETE FROM risk_alert_consent");assertTrue(symptomChange());assertTrue(gapSeries().coverageUncertain)}
    suspend fun symptomPendingWithoutStreamIsInvalidated() {seedSymptomParent();consent(true);capture(bound(sessionManager()));assertTrue(symptomChange());assertEquals(1L,attemptCount("INVALIDATED"));assertNoCompletionWrites()}
    suspend fun symptomEmptyPlanStillWrites() {seedSymptomParent();mutate("DELETE FROM disease_risk_monitoring_configuration");assertTrue(symptomChange());assertEquals(1L,tableCount("occurrence_symptom_cross_ref"));assertNoCompletionWrites()}
    suspend fun symptomRetainsLinkedAndOtherDiseaseHistory() {seedSymptomParent();activeGapSeries();mutate("UPDATE disease_risk_evaluation SET block_id=3,disease_id=4");mutate("INSERT INTO disease_risk_evaluation(evaluation_id,vineyard_id,block_id,disease_id) VALUES(98,2,3,4),(99,2,3,5)");assertTrue(symptomChange());assertEquals(2L,count());assertEquals(1L,tableCount("risk_alert_receipt"))}
    suspend fun symptomResetsOnlyAffectedDiseaseState() {seedSymptomParent();activeGapSeries();mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','v','x','{}',99),(2,3,5,'BOTRYTIS','v','x','{}',99)");assertTrue(symptomChange());assertEquals(1L,tableCount("disease_risk_model_state"))}
}

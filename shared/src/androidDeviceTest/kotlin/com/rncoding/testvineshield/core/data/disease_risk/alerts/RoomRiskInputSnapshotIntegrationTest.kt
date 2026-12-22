package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.room.*
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.assess
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.evidence
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.backup.BackupTablePolicy
import com.rncoding.testvineshield.core.data.backup.seedProtectedRestoreGraph
import com.rncoding.testvineshield.core.data.disease_risk.*
import com.rncoding.testvineshield.core.data.local.database.*
import com.rncoding.testvineshield.core.data.local.database.entities.UserEntity
import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.disease_risk.powdery.PowderyMildewUcDavisDiseaseRiskModel
import com.rncoding.testvineshield.core.domain.disease_risk.wetness.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.datetime.*
import kotlin.test.*

class RoomRiskInputSnapshotIntegrationTest {
    @Test fun generatedDaoReadsShareSnapshotAndStaleCommitPreservesResults() = runBlocking {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-risk-snapshot-${UUID.randomUUID()}");check(root.mkdirs())
            val database=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"snapshot.db").absolutePath)
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING))
            try {
                val owner=database.userDao().insertUser(UserEntity(email="snapshot@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                val seededStreamKey=database.useReaderConnection {sql ->sql.usePrepared("SELECT stream_key FROM risk_alert_stream") {row ->
                    check(row.step());row.getText(0).also {assertFalse(row.step(),"Fixture must begin with one declared journal stream")}
                }}
                val zone=TimeZone.of("Europe/Sofia")
                val start=LocalDate(2026,12,1).atStartOfDayIn(zone).toEpochMilliseconds()
                val time=LocalDate(2026,12,3).atStartOfDayIn(zone).toEpochMilliseconds()+60_000L
                val spec=BackupTablePolicy.tables.single { it.name=="weather_history" }
                database.useWriterConnection { sql -> sql.immediateTransaction {
                    usePrepared("DELETE FROM disease_risk_model_state") { check(!it.step()) }
                    for(hour in 0 until 48) {
                        val values=spec.columns.joinToString(",") { col -> when(col) {
                            "weather_id" -> (200+hour).toString()
                            "timestamp" -> (start+hour*3_600_000L).toString()
                            "temperature_2m" -> "24.0"
                            else -> "\"$col\""
                        } }
                        usePrepared("INSERT INTO weather_history(${spec.columns.joinToString(",") { "\"$it\"" }}) SELECT $values FROM weather_history WHERE weather_id=100") { check(!it.step()) }
                        usePrepared("INSERT INTO weather_history_source(weather_id,generation,fetched_at,latitude,longitude,time_zone) SELECT ${200+hour},generation,fetched_at,latitude,longitude,time_zone FROM weather_history_source WHERE weather_id=100") { check(!it.step()) }
                    }
                    usePrepared("DELETE FROM weather_history WHERE weather_id=100") { check(!it.step()) }
                } }
                val ready=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
                val actualWeather=DefaultDiseaseRiskWeatherProvider(database.weatherCacheDao(),DiseaseRiskWeatherEnricher(WeatherBasedLeafWetnessEstimator()))
                var pause=true
                val weather=object : DiseaseRiskWeatherProvider {
                    override suspend fun getHistoricalWeather(vineyardId:Long,startTimestamp:Long,endTimestamp:Long):List<DiseaseRiskWeatherPoint> {
                        val first=actualWeather.getHistoricalWeather(vineyardId,startTimestamp,endTimestamp)
                        if(pause) {
                            ready.complete(Unit);release.await()
                            val second=actualWeather.getHistoricalWeather(vineyardId,startTimestamp,endTimestamp)
                            assertEquals(first,second,"Both real DAO calls must use the pinned capture snapshot")
                            return second
                        }
                        return first
                    }
                }
                val codec=DiseaseRiskStateCodec()
                val persistence=DefaultDiseaseRiskPersistence(database.diseaseRiskDao(),codec,database)
                val factory=DiseaseRiskInputFactoryImpl(
                    DiseaseRiskMonitoringConfigurationRepositoryImpl(database.diseaseRiskMonitoringConfigurationDao(),DiseaseRiskEvaluationCoordinator(),database,com.rncoding.testvineshield.core.data.disease_risk.riskTestSessionManager(owner),com.rncoding.testvineshield.core.data.time.SystemAppClock()),
                    DefaultDiseaseRiskVineyardContextProvider(database.vineyardDao()),DefaultDiseaseRiskWeatherWindowPolicy(),weather,
                    DefaultDiseaseRiskHostContextProvider(database.blockDao(),database.diseaseOccurrenceDao()))
                val sessions=com.rncoding.testvineshield.core.data.disease_risk.riskTestSessionManager(owner)
                val model=PowderyMildewUcDavisDiseaseRiskModel()
                val snapshots=SessionBoundDiseaseRiskInputSnapshots(database,RoomDiseaseRiskInputSnapshots(database,factory,persistence,codec),sessions,DiseaseRiskModelRegistry(listOf(model)),com.rncoding.testvineshield.core.data.time.SystemAppClock(),AndroidRiskAlertSha256,RoomRiskAlertAttemptStartupReconciler(database,com.rncoding.testvineshield.core.data.time.SystemAppClock()))
                coroutineScope {
                    val original=(sessions.issueOperationPermit(owner) as com.rncoding.testvineshield.core.domain.error.Result.Success).data
                    val pending=async(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(original,100)) { snapshots.capture(model,100,100,100,time) }
                    try {
                        withTimeout(10_000) { ready.await() }
                        database.useWriterConnection { sql -> sql.usePrepared("UPDATE weather_history SET temperature_2m=25 WHERE weather_id=200") { check(!it.step()) } }
                        release.complete(Unit)
                        val capture=withTimeout(10_000) { pending.await() }
                        val input=assertIs<DiseaseRiskInputResult.Success>(capture.inputResult).input
                        assertEquals(24.0,input.hourlyWeather.first().temperatureCelsius)
                        val evaluation=model.evaluate(input,null,time)
                        assertFalse(snapshots.commit(capture,evaluation))
                        database.useReaderConnection { sql -> sql.usePrepared("SELECT count(*) FROM disease_risk_evaluation") { check(it.step());assertEquals(1L,it.getLong(0)) } }
                        pause=false
                        RoomRiskSnapshotTransactions(database).write {sql ->
                            val startDate=sql.statement("SELECT monitoring_start_date FROM disease_risk_monitoring_configuration WHERE vineyard_id=100 AND block_id=100 AND disease_id=100 AND model_type='POWDERY_MILDEW_UC_DAVIS'") {row ->check(row.step());LocalDate.parse(row.getText(0))}
                            RiskAlertConsentStore().decide(sql,com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertConsentScope(owner,100,100,100,model.modelType,model.modelVersion,startDate),owner,0,true,time)
                        }
                        val fresh=snapshots.capture(model,100,100,100,time)
                        val freshInput=assertIs<DiseaseRiskInputResult.Success>(fresh.inputResult).input
                        assertEquals(25.0,freshInput.hourlyWeather.first().temperatureCelsius)
                        database.useReaderConnection {sql ->sql.usePrepared("SELECT outcome FROM risk_alert_attempt") {row ->check(row.step());assertEquals("CAPTURED",row.getText(0));assertFalse(row.step())}}
                        assertTrue(snapshots.commit(fresh,model.evaluate(freshInput,null,time)))
                        val runtimeStreamKey=database.useReaderConnection {sql ->sql.usePrepared("SELECT a.outcome,a.evaluation_id,r.evaluation_id,r.stream_key FROM risk_alert_attempt a JOIN risk_alert_receipt r ON r.evaluation_id=a.evaluation_id") {row ->
                            check(row.step());assertEquals("COMMITTED",row.getText(0));assertEquals(row.getLong(1),row.getLong(2))
                            row.getText(3).also {assertFalse(row.step(),"The single runtime attempt must link exactly one receipt")}
                        }}
                        assertNotEquals(seededStreamKey,runtimeStreamKey)
                        val beforeGapStreams=RoomRiskSnapshotTransactions(database).read {sql ->RiskInputGapStore.observe(sql,owner,100,100,100,model.modelType)}
                        assertEquals(setOf(seededStreamKey,runtimeStreamKey),beforeGapStreams.map {it.scope.canonicalKey}.toSet())
                        assertEquals(2,beforeGapStreams.size)
                        val beforeGap=database.useReaderConnection {sql ->sql.usePrepared("SELECT count(*) FROM disease_risk_evaluation") {check(it.step());it.getLong(0)}}
                        val missing=snapshots.capture(model,100,100,100,time+86_400_000L)
                        assertIs<DiseaseRiskInputResult.InsufficientWeather>(missing.inputResult)
                        RoomRiskSnapshotTransactions(database).read {sql ->
                            val observed=RiskInputGapStore.observe(sql,owner,100,100,100,model.modelType)
                            assertEquals(setOf(seededStreamKey,runtimeStreamKey),observed.map {it.scope.canonicalKey}.toSet())
                            assertEquals(2,observed.size)
                            val store=RiskAlertJournalStore(object:RiskAlertJournalDatabase {override suspend fun <T> transaction(block:suspend RiskAlertJournalSql.()->T):T=block(sql)},{resourceOwner,actor ->resourceOwner==owner && actor==owner})
                            for(stream in observed) {
                                val before=beforeGapStreams.single {it.scope.canonicalKey==stream.scope.canonicalKey}
                                val uncertain=assertNotNull(store.load(stream.scope,owner));assertTrue(uncertain.coverageUncertain)
                                assertEquals(before.revision+1,uncertain.revision)
                                assertEquals(RiskAlertJournalCodec.decodeState(before.body).latest.canonicalKey,uncertain.value.latest.canonicalKey)
                                assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason.COVERAGE_GAP,uncertain.inputGap)
                            }
                        }
                        database.useReaderConnection {sql ->sql.usePrepared("SELECT count(*) FROM disease_risk_evaluation") {check(it.step());assertEquals(beforeGap,it.getLong(0))}}
                        val failureCapsule=RoomRiskSnapshotTransactions(database).read {captureRiskInputFailureHistory(it,owner,10,4194304)}.single()
                        val failureRow=RiskInputFailureHistoryCodec.cells(failureCapsule.body)
                        assertEquals("WEATHER_UNAVAILABLE",failureRow[10]);assertEquals("PROTECTED",failureRow[17]);assertEquals(owner.toString(),failureRow[16])
                        assertEquals(time+86_400_000L,failureRow[8]!!.toLong())
                        val beforeLogout=snapshots.capture(model,100,100,100,time)
                        sessions.clearSession()
                        assertFalse(snapshots.commit(beforeLogout,model.evaluate(freshInput,null,time)))
                    } finally { release.complete(Unit);pending.cancelAndJoin() }
                }
            } finally { database.close();check(root.deleteRecursively()) }
        }
    }

    @Test fun startupInterruptsPriorCaptureAndPreservesItAfterRoomReopen()=runBlocking {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-attempt-startup-${UUID.randomUUID()}");check(root.mkdirs())
            fun open()=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"startup.db").absolutePath))
            var database=open()
            try {
                val owner=database.userDao().insertUser(UserEntity(email="startup-attempt@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                val ids=database.useReaderConnection {c ->c.usePrepared("SELECT vineyard_id,block_id,disease_id,model_type FROM disease_risk_monitoring_configuration LIMIT 1") {row ->check(row.step());listOf(row.getLong(0).toString(),row.getLong(1).toString(),row.getLong(2).toString(),row.getText(3))}}
                val input=DiseaseRiskInput(ids[2].toLong(),ids[0].toLong(),ids[1].toLong(),"UTC",listOf(DiseaseRiskWeatherPoint(0,20.0,null,null,null,null,null,null,null)),emptyList(),DiseaseRiskHostContext(null,null,emptyList()),LocalDate(1970,1,1))
                // Declared historical fixture: not an authenticated live model capture or restored grant.
                val captured=listOf("00000000-0000-0000-0000-000000000001",owner.toString(),ids[0],ids[1],ids[2],ids[3],"fixture-model","risk-alert-consent-v1","1","3600002","3600001","0","3600000",RiskCapturedInputCodec.encode(input),"risk-input-source-v2;historical-fixture",null,null,"1","CAPTURED",null,null)
                RiskAttemptHistoryCodec.encode(captured)
                RoomRiskSnapshotTransactions(database).write {sql ->
                    val values:List<Any?> =captured.mapIndexed {i,value ->if(value==null)null else if(i in RiskAttemptHistoryCodec.numeric)value.toLong() else value}
                    sql.execute("INSERT INTO risk_alert_attempt(${RiskAlertAttemptSchema.columns.joinToString(",")}) VALUES(${captured.indices.joinToString(","){"?${it+1}"}})",*values.toTypedArray())
                }
                suspend fun evaluations()=database.useReaderConnection {c ->c.usePrepared("SELECT count(*) FROM disease_risk_evaluation") {check(it.step());it.getLong(0)}}
                val before=evaluations()
                val clock=object:com.rncoding.testvineshield.core.domain.time.AppClock {
                    override fun nowMillis()=4_000_000L
                    override fun today(timeZoneId:String)=LocalDate(1970,1,1)
                }
                val startup=RoomRiskAlertAttemptStartupReconciler(database,clock)
                assertEquals(1L,startup.reconcile().interrupted);assertEquals(1L,startup.reconcile().interrupted)
                database.close();database=open()
                val terminal=RoomRiskSnapshotTransactions(database).read {RiskAlertAttemptStore().read(it,captured[0]!!)}!!
                assertEquals(captured.take(17),terminal.take(17));assertEquals("2",terminal[17]);assertEquals("INTERRUPTED",terminal[18]);assertEquals("4000000",terminal[19]);assertNull(terminal[20]);assertEquals(before,evaluations())
                assertEquals(0L,RoomRiskAlertAttemptStartupReconciler(database,clock).reconcile().interrupted)
                val capsule=RoomRiskSnapshotTransactions(database).read {captureRiskAttemptHistory(it,owner,10,4194304)}.single()
                assertEquals(terminal,RiskAttemptHistoryCodec.cells(capsule.body))
            } finally {database.close();check(root.deleteRecursively())}
        }
    }
    @Test fun sourceMutationKernelSharesGeneratedRoomWriter():Unit=runBlocking {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-source-mutation-${UUID.randomUUID()}");check(root.mkdirs())
            val database=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"source.db").absolutePath))
            try {
                val owner=database.userDao().insertUser(UserEntity(email="source-mutation@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                val tx=RoomRiskSnapshotTransactions(database)
                val selected=database.useReaderConnection {c ->c.usePrepared("SELECT vineyard_id,block_id,disease_id,model_type FROM disease_risk_monitoring_configuration LIMIT 1") {s ->check(s.step());RiskSourceMutationScope(s.getLong(0),s.getLong(1),s.getLong(2),DiseaseRiskModelType.valueOf(s.getText(3)))}}
                val result=tx.write {sql ->RiskSourceMutationStore.mutate(sql,owner,owner,listOf(selected),RiskSourceMutationKind.HOST_EVIDENCE,System.currentTimeMillis()) {same ->
                    same.execute("UPDATE vineyard SET elevation=COALESCE(elevation,0)+1 WHERE vineyard_id=?1",selected.vineyardId)
                }}
                assertEquals(1,result.changedScopes);assertEquals(1,result.invalidatedStreams);assertEquals(0L,result.invalidatedAttempts)
                tx.read {sql ->
                    val stream=RiskInputGapStore.observe(sql,owner,selected.vineyardId,selected.blockId,selected.diseaseId,selected.modelType).single()
                    val journal=RiskAlertJournalStore(object:RiskAlertJournalDatabase {override suspend fun <T> transaction(block:suspend RiskAlertJournalSql.()->T):T=block(sql)},{o,a ->o==owner && a==owner})
                    val stored=assertNotNull(journal.load(stream.scope,owner));assertTrue(stored.coverageUncertain)
                    assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason.EVIDENCE_REVISED,stored.inputGap)
                }
            } finally {database.close();check(root.deleteRecursively())}
        }
    }

    @Test fun monitoringRepositoryInvalidatesInsideGeneratedRoomTransaction():Unit=runBlocking {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-monitoring-binding-${UUID.randomUUID()}");check(root.mkdirs())
            val database=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"monitoring.db").absolutePath))
            try {
                val owner=database.userDao().insertUser(UserEntity(email="monitoring-binding@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                val repo=DiseaseRiskMonitoringConfigurationRepositoryImpl(database.diseaseRiskMonitoringConfigurationDao(),DiseaseRiskEvaluationCoordinator(),database,com.rncoding.testvineshield.core.data.disease_risk.riskTestSessionManager(owner),com.rncoding.testvineshield.core.data.time.SystemAppClock())
                val config=repo.getEnabledConfigurationsForVineyard(100).single()
                val tx=RoomRiskSnapshotTransactions(database)
                tx.write {sql ->
                    val scope=com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertConsentScope(owner,100,100,100,config.modelType,"fixture-model",config.monitoringStartDate)
                    assertEquals(ConsentWriteOutcome.APPLIED,RiskAlertConsentStore().decide(sql,scope,owner,0,true,99).outcome)
                }
                suspend fun stored()=tx.read {sql ->
                    val stream=RiskInputGapStore.observe(sql,owner,100,100,100,config.modelType).single()
                    RiskAlertJournalStore(object:RiskAlertJournalDatabase {override suspend fun <T> transaction(block:suspend RiskAlertJournalSql.()->T):T=block(sql)},{o,a ->o==owner && a==owner}).load(stream.scope,owner)!!
                }
                val before=stored();repo.saveConfiguration(config.copy(enabled=false))
                val changed=stored();assertEquals(before.revision+1,changed.revision);assertTrue(changed.coverageUncertain)
                assertEquals(com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason.CONFIGURATION_CHANGED,changed.inputGap)
                assertEquals(before.value.latest.canonicalKey,changed.value.latest.canonicalKey)
                database.useReaderConnection {c ->c.usePrepared("SELECT enabled,updated_by,last_action FROM risk_alert_consent") {s ->check(s.step());assertEquals(0L,s.getLong(0));assertTrue(s.isNull(1));assertEquals("MONITORING_CHANGED",s.getText(2));assertFalse(s.step())}}
                repo.saveConfiguration(config.copy(enabled=false));assertEquals(changed.revision,stored().revision)
                repo.deleteConfiguration(100,100,100,config.modelType)
                assertNull(repo.getConfiguration(100,100,100,config.modelType));assertEquals(changed.revision+1,stored().revision)
                database.useReaderConnection {c ->
                    c.usePrepared("SELECT count(*) FROM disease_risk_evaluation") {check(it.step());assertEquals(1L,it.getLong(0))}
                    c.usePrepared("SELECT count(*) FROM risk_alert_receipt") {check(it.step());assertEquals(1L,it.getLong(0))}
                    c.usePrepared("SELECT count(*) FROM disease_risk_model_state") {check(it.step());assertEquals(0L,it.getLong(0))}
                }
            } finally {database.close();check(root.deleteRecursively())}
        }
    }

    @Test fun weatherCandidatePlannerReadsGeneratedRoomWithoutInvalidation():Unit=runBlocking {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-weather-plan-${UUID.randomUUID()}");check(root.mkdirs())
            val database=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"weather-plan.db").absolutePath))
            try {
                val owner=database.userDao().insertUser(UserEntity(email="weather-plan@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                val tx=RoomRiskSnapshotTransactions(database)
                tx.write {it.execute("UPDATE vineyard SET latitude=42,longitude=23,time_zone='UTC' WHERE vineyard_id=100")}
                val now=System.currentTimeMillis()
                val request=assertNotNull(database.weatherCacheDao().begin(100,42.0,23.0,"UTC","history",now))
                val before=database.useReaderConnection {c ->c.usePrepared("SELECT revision,payload FROM risk_alert_stream") {check(it.step());Pair(it.getLong(0),it.getText(1))}}
                val plan=tx.read {RiskWeatherMutationPlanner.select(it,request,owner,listOf(0,3600000),now)}!!
                assertEquals(1,plan.scopes.size);assertEquals(100L,plan.scopes.single().blockId);assertEquals(0L,plan.selectedStart);assertEquals(7200000L,plan.selectedEnd)
                database.useReaderConnection {c ->c.usePrepared("SELECT revision,payload FROM risk_alert_stream") {check(it.step());assertEquals(before,Pair(it.getLong(0),it.getText(1)));assertFalse(it.step())}}
                tx.read {assertNull(RiskWeatherMutationPlanner.select(it,request.copy(token="stale"),owner,listOf(0),now))}
            } finally {database.close();check(root.deleteRecursively())}
        }
    }

    private suspend fun checkPreservingWeatherCompletion(driver:androidx.sqlite.SQLiteDriver) {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-weather-completion-${UUID.randomUUID()}");check(root.mkdirs())
            val database=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"complete.db").absolutePath),driver)
            try {
                val owner=database.userDao().insertUser(UserEntity(email="weather-completion@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                val type=DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS
                val evaluation=assertNotNull(database.diseaseRiskDao().getLatestEvaluation(100,100,100,type.name))
                val state=assertNotNull(database.diseaseRiskDao().getModelState(100,100,100,type.name))
                val tx=RoomRiskSnapshotTransactions(database)
                // Build an explicit old-source fixture. The existing location trigger clears caches;
                // restore declared synthetic history afterwards, before testing weather completion.
                tx.write {it.execute("UPDATE vineyard SET latitude=42,longitude=23,time_zone='UTC' WHERE vineyard_id=100")}
                database.diseaseRiskDao().upsertEvaluation(evaluation)
                database.diseaseRiskDao().upsertEvaluation(evaluation.copy(evaluationId=888))
                database.diseaseRiskDao().upsertModelState(state)
                tx.write {it.execute("UPDATE risk_alert_receipt SET evaluation_id=?1",evaluation.evaluationId)}
                val cache=database.weatherCacheDao()
                val old=database.useReaderConnection {c ->c.usePrepared("SELECT timestamp FROM weather_history WHERE vineyard_id=100 ORDER BY timestamp LIMIT 1") {check(it.step());it.getLong(0)}}
                val row=assertNotNull(cache.historyAt(100,old)).copy(hourlyTemp2m=21.0)
                val now=System.currentTimeMillis()
                val request=assertNotNull(cache.begin(100,42.0,23.0,"UTC","history",now))
                assertFailsWith<IllegalStateException> {tx.write {sql ->
                    RiskWeatherCompletionStore.complete(sql,request,owner,listOf(row.timestamp),now) {
                        cache.completeHistoryPreservingGenerated(request,listOf(row),now)
                        error("controlled fault after nested DAO completion")
                    }
                }}
                assertEquals("started",cache.status(100,"history")!!.state)
                val first=tx.write {sql ->RiskWeatherCompletionStore.complete(sql,request,owner,listOf(row.timestamp),now) {cache.completeHistoryPreservingGenerated(request,listOf(row),now)}}!!
                assertEquals(RiskWeatherCompletionOutcome(0,1,0),first)
                assertEquals(21.0,cache.historyAt(100,old)!!.hourlyTemp2m)
                assertNull(database.diseaseRiskDao().getModelState(100,100,100,type.name))
                database.useReaderConnection {c ->
                    c.usePrepared("SELECT count(*) FROM disease_risk_evaluation") {check(it.step());assertEquals(1L,it.getLong(0))}
                    c.usePrepared("SELECT evaluation_id FROM risk_alert_receipt") {check(it.step());assertEquals(evaluation.evaluationId,it.getLong(0));assertFalse(it.step())}
                }
                val stream=tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()}
                assertEquals(2L,stream.revision)
                val next=assertNotNull(cache.begin(100,42.0,23.0,"UTC","history",now+1))
                assertEquals(RiskWeatherCompletionOutcome(0,0,0),tx.write {sql ->RiskWeatherCompletionStore.complete(sql,next,owner,listOf(row.timestamp),now+2) {cache.completeHistoryPreservingGenerated(next,listOf(row.copy(hourlyTemp2m=99.0)),now+2)}})
                assertEquals(21.0,cache.historyAt(100,old)!!.hourlyTemp2m)
                val append=row.copy(weatherId=0,timestamp=86400000,hourlyTemp2m=22.0)
                val appendRequest=assertNotNull(cache.begin(100,42.0,23.0,"UTC","history",now+3))
                assertEquals(RiskWeatherCompletionOutcome(1,0,0),tx.write {sql ->RiskWeatherCompletionStore.complete(sql,appendRequest,owner,listOf(append.timestamp),now+4) {cache.completeHistoryPreservingGenerated(appendRequest,listOf(append),now+4)}})
                assertEquals(stream,tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()})
            } finally {database.close();check(root.deleteRecursively())}
        }
    }

    @Test fun preservingWeatherCompletionSharesGeneratedRoomWriter():Unit=runBlocking {
        checkPreservingWeatherCompletion(androidx.sqlite.driver.bundled.BundledSQLiteDriver())
    }
    @Test fun preservingWeatherCompletionSharesKeyedGeneratedRoomWriter():Unit=runBlocking {
        io.github.pasichdev.sealite.SealiteKey.raw(ByteArray(32){7}).use {key ->
            io.github.pasichdev.sealite.SealiteDriver(key).use {driver ->checkPreservingWeatherCompletion(driver)}
        }
    }
    private suspend fun checkWeatherRepositoryAuthority(driver:androidx.sqlite.SQLiteDriver) {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-weather-authority-${UUID.randomUUID()}");check(root.mkdirs())
            val database=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"authority.db").absolutePath),driver)
            try {
                val owner=database.userDao().insertUser(UserEntity(email="weather-authority@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                val type=DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS
                val evaluation=assertNotNull(database.diseaseRiskDao().getLatestEvaluation(100,100,100,type.name))
                val tx=RoomRiskSnapshotTransactions(database)
                tx.write {it.execute("UPDATE vineyard SET latitude=42,longitude=23,time_zone='UTC' WHERE vineyard_id=100")}
                database.diseaseRiskDao().upsertEvaluation(evaluation)
                tx.write {it.execute("UPDATE risk_alert_receipt SET evaluation_id=?1",evaluation.evaluationId)}
                val sessions=com.rncoding.testvineshield.core.data.disease_risk.riskTestSessionManager(owner)
                var calls=0;var reloginDuringHttp=false
                val remote=object:com.rncoding.testvineshield.core.data.datasource.WeatherRemoteDataSource {
                    override suspend fun fetchWeather(latitude:Double,longitude:Double,timeZone:String):com.rncoding.testvineshield.core.data.remote.dto.WeatherDto {
                        calls++
                        // This must be possible during HTTP: no session guard/Room writer is held.
                        if(reloginDuringHttp) {sessions.clearSession();sessions.createSession(owner)}
                        // Unix zero is invalid under the network contract; use a completed positive hour.
                        return com.rncoding.testvineshield.core.data.remote.WeatherResponseFixtures.response(1,3_600L).copy(latitude=42.0,longitude=23.0,timezone="UTC")
                    }
                    override suspend fun fetchWeatherForecast(latitude:Double,longitude:Double,timeZone:String):com.rncoding.testvineshield.core.data.remote.dto.WeatherDto=error("No forecast request expected")
                }
                val repository=com.rncoding.testvineshield.core.data.repository.WeatherHistoryRepositoryImpl(remote,database.vineyardDao(),com.rncoding.testvineshield.core.data.local.mappers.WeatherHistoryMapper(),database.weatherCacheDao(),database,sessions,com.rncoding.testvineshield.core.data.time.SystemAppClock())
                val firstRefresh=repository.refreshWeatherHistory(100,42.0,23.0)
                assertIs<com.rncoding.testvineshield.core.domain.error.Result.Success<*>>(firstRefresh,"Initial authorized weather refresh failed: $firstRefresh")
                assertEquals(1,calls)
                database.useReaderConnection {c ->c.usePrepared("SELECT evaluation_id FROM risk_alert_receipt") {check(it.step());assertEquals(evaluation.evaluationId,it.getLong(0))}}
                val before=tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type)}
                reloginDuringHttp=true
                val denied=assertIs<com.rncoding.testvineshield.core.domain.error.Result.Error<*>>(repository.refreshWeatherHistory(100,42.0,23.0))
                assertEquals(com.rncoding.testvineshield.core.domain.error.AuthError.NoActiveSession,denied.error);assertEquals(2,calls)
                assertEquals(before,tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type)})
                assertEquals("started",database.weatherCacheDao().status(100,"history")!!.state)
                sessions.clearSession()
                assertIs<com.rncoding.testvineshield.core.domain.error.Result.Error<*>>(repository.refreshWeatherHistory(100,42.0,23.0));assertEquals(2,calls)
            } finally {database.close();check(root.deleteRecursively())}
        }
    }
    @Test fun weatherRepositoryRetainsOriginalAuthorityAcrossHttp():Unit=runBlocking {checkWeatherRepositoryAuthority(androidx.sqlite.driver.bundled.BundledSQLiteDriver())}
    @Test fun keyedWeatherRepositoryRetainsOriginalAuthorityAcrossHttp():Unit=runBlocking {
        io.github.pasichdev.sealite.SealiteKey.raw(ByteArray(32){7}).use {key ->io.github.pasichdev.sealite.SealiteDriver(key).use {checkWeatherRepositoryAuthority(it)}}
    }


    private suspend fun checkContextImpactSelection(driver:androidx.sqlite.SQLiteDriver) {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-context-plan-${UUID.randomUUID()}");check(root.mkdirs())
            val database=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"context.db").absolutePath),driver)
            try {
                val owner=database.userDao().insertUser(UserEntity(email="context-plan@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                val tx=RoomRiskSnapshotTransactions(database)
                val expected=RiskSourceMutationScope(100,100,100,DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS)
                val selected=tx.write {RiskContextMutationPlanner.select(it,owner,100)}
                assertEquals(listOf(expected),selected.scopes);assertEquals(1,selected.selectedStreams)
                assertEquals(selected,tx.read {RiskContextMutationPlanner.select(it,owner,100,100)})
                val before=database.useReaderConnection {c ->c.usePrepared("SELECT revision,payload FROM risk_alert_stream") {check(it.step());Pair(it.getLong(0),it.getText(1))}}
                tx.write {sql ->
                    sql.execute("DELETE FROM disease_risk_monitoring_configuration")
                    sql.execute("DELETE FROM disease_risk_model_state")
                }
                val historical=tx.write {RiskContextMutationPlanner.select(it,owner,100)}
                assertEquals(listOf(expected),historical.scopes);assertEquals(1,historical.selectedStreams)
                assertFails {tx.read {RiskContextMutationPlanner.select(it,owner,100,999)}}
                assertFails {tx.read {RiskContextMutationPlanner.select(it,owner+1,100)}}
                database.useReaderConnection {c ->c.usePrepared("SELECT revision,payload FROM risk_alert_stream") {check(it.step());assertEquals(before,Pair(it.getLong(0),it.getText(1)));assertFalse(it.step())}}
            } finally {database.close();check(root.deleteRecursively())}
        }
    }
    @Test fun contextImpactSelectionSharesGeneratedRoomConnection():Unit=runBlocking {checkContextImpactSelection(androidx.sqlite.driver.bundled.BundledSQLiteDriver())}
    @Test fun keyedContextImpactSelectionSharesGeneratedRoomConnection():Unit=runBlocking {
        io.github.pasichdev.sealite.SealiteKey.raw(ByteArray(32){7}).use {key ->io.github.pasichdev.sealite.SealiteDriver(key).use {checkContextImpactSelection(it)}}
    }


    // Retained qualification: schema20 production builder now installs the same preserving trigger.
    private suspend fun checkPreservingContextTrigger(driver:androidx.sqlite.SQLiteDriver) {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-context-trigger-${UUID.randomUUID()}");check(root.mkdirs())
            val database=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"context.db").absolutePath),driver)
            try {
                val owner=database.userDao().insertUser(UserEntity(email="context-trigger@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                val type=DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS
                val evaluation=assertNotNull(database.diseaseRiskDao().getLatestEvaluation(100,100,100,type.name))
                database.diseaseRiskDao().upsertEvaluation(evaluation.copy(evaluationId=888))
                val tx=RoomRiskSnapshotTransactions(database)
                tx.write {it.execute("UPDATE risk_alert_receipt SET evaluation_id=?1",evaluation.evaluationId)}
                val before=database.useReaderConnection {c ->c.usePrepared("SELECT revision,payload FROM risk_alert_stream") {check(it.step());Pair(it.getLong(0),it.getText(1))}}
                val oldGeneration=database.weatherCacheDao().generation(100)
                tx.write {sql ->
                    for(statement in RiskContextCleanupTrigger.replacementStatements)sql.execute(statement)
                    sql.execute("UPDATE vineyard SET latitude=42,longitude=23,time_zone='UTC' WHERE vineyard_id=100")
                }
                assertNotEquals(oldGeneration,database.weatherCacheDao().generation(100))
                database.useReaderConnection {c ->
                    c.usePrepared("SELECT evaluation_id FROM disease_risk_evaluation") {check(it.step());assertEquals(evaluation.evaluationId,it.getLong(0));assertFalse(it.step())}
                    c.usePrepared("SELECT evaluation_id FROM risk_alert_receipt") {check(it.step());assertEquals(evaluation.evaluationId,it.getLong(0));assertFalse(it.step())}
                    c.usePrepared("SELECT revision,payload FROM risk_alert_stream") {check(it.step());assertEquals(before,Pair(it.getLong(0),it.getText(1)));assertFalse(it.step())}
                    c.usePrepared("SELECT count(*) FROM disease_risk_model_state") {check(it.step());assertEquals(0L,it.getLong(0))}
                }
                val generation=database.weatherCacheDao().generation(100)
                assertFailsWith<IllegalStateException> {tx.write {sql ->sql.execute("UPDATE vineyard SET latitude=43 WHERE vineyard_id=100");error("controlled failure after context trigger")}}
                assertEquals(generation,database.weatherCacheDao().generation(100))
                database.useReaderConnection {c ->c.usePrepared("SELECT latitude FROM vineyard WHERE vineyard_id=100") {check(it.step());assertEquals(42.0,it.getDouble(0))}}
            } finally {database.close();check(root.deleteRecursively())}
        }
    }
    @Test fun preservingContextCleanupRunsOnGeneratedRoomWriter():Unit=runBlocking {checkPreservingContextTrigger(androidx.sqlite.driver.bundled.BundledSQLiteDriver())}
    @Test fun keyedPreservingContextCleanupRunsOnGeneratedRoomWriter():Unit=runBlocking {
        io.github.pasichdev.sealite.SealiteKey.raw(ByteArray(32){7}).use {key ->io.github.pasichdev.sealite.SealiteDriver(key).use {checkPreservingContextTrigger(it)}}
    }


    private suspend fun checkBoundVineyardContextEdit(driver:androidx.sqlite.SQLiteDriver) {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-vineyard-edit-${UUID.randomUUID()}");check(root.mkdirs())
            val database=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"edit.db").absolutePath),driver)
            try {
                val owner=database.userDao().insertUser(UserEntity(email="vineyard-edit@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                val sessions=com.rncoding.testvineshield.core.data.disease_risk.riskTestSessionManager(owner)
                val mapper=com.rncoding.testvineshield.core.data.local.mappers.VineyardMapper()
                val vineyard=mapper.entityToDomain(assertNotNull(database.vineyardDao().getVineyard(owner,100)))
                val repository=com.rncoding.testvineshield.core.data.repository.VineyardRepositoryImpl(
                    vineyardDao=database.vineyardDao(),vineyardMapper=mapper,vineyardSummaryMapper=com.rncoding.testvineshield.core.data.local.mappers.VineyardSummaryMapper(),
                    blockDao=database.blockDao(),weatherHistoryDao=database.weatherHistoryDao(),weatherCalculationsDao=database.weatherCalculationsDao(),
                    diseaseOccurrenceDao=database.diseaseOccurrenceDao(),diseaseAlertDao=database.diseaseAlertDao(),
                    blockSummaryMapper=com.rncoding.testvineshield.core.data.local.mappers.BlockSummaryMapper(),
                    vineyardWeatherSummaryMapper=com.rncoding.testvineshield.core.data.local.mappers.VineyardWeatherSummaryMapper(),
                    vineyardWeatherRiskSummaryMapper=com.rncoding.testvineshield.core.data.local.mappers.VineyardWeatherRiskSummaryMapper(),
                    diseaseOccurrenceSummaryMapper=com.rncoding.testvineshield.core.data.local.mappers.DiseaseOccurrenceSummaryMapper(),
                    diseaseAlertSummaryMapper=com.rncoding.testvineshield.core.data.local.mappers.DiseaseAlertSummaryMapper(),
                    database=database,sessions=sessions,clock=com.rncoding.testvineshield.core.data.time.SystemAppClock()
                )
                val tx=RoomRiskSnapshotTransactions(database)
                tx.write {it.execute("UPDATE risk_alert_receipt SET evaluation_id=100")}
                val type=DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS
                val before=tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()}
                val metadata=repository.updateVineyard(vineyard.copy(name="renamed"))
                assertIs<com.rncoding.testvineshield.core.domain.error.Result.Success<*>>(metadata,"Metadata update failed: $metadata")
                assertEquals(before,tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()})
                val edited=vineyard.copy(name="edited",latitude=42.0,longitude=23.0,timeZone="UTC",elevation=500.5)
                val changed=repository.updateVineyard(edited)
                assertIs<com.rncoding.testvineshield.core.domain.error.Result.Success<*>>(changed,"Context update failed: $changed")
                val after=tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()}
                assertEquals(before.revision+1,after.revision)
                assertEquals(42.0,database.vineyardDao().getVineyard(owner,100)!!.latitude)
                database.useReaderConnection {c ->
                    c.usePrepared("SELECT evaluation_id FROM risk_alert_receipt") {check(it.step());assertEquals(100L,it.getLong(0));assertFalse(it.step())}
                    c.usePrepared("SELECT count(*) FROM disease_risk_model_state") {check(it.step());assertEquals(0L,it.getLong(0))}
                }
                val permit=(sessions.issueOperationPermit(owner) as com.rncoding.testvineshield.core.domain.error.Result.Success).data
                sessions.clearSession();sessions.createSession(owner)
                val denied=withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,100)) {repository.updateVineyard(edited.copy(name="must-not-save"))}
                assertEquals(com.rncoding.testvineshield.core.domain.error.Result.Error(com.rncoding.testvineshield.core.domain.error.AuthError.NoActiveSession),denied)
                assertEquals("edited",database.vineyardDao().getVineyard(owner,100)!!.name)
            } finally {database.close();check(root.deleteRecursively())}
        }
    }
    @Test fun vineyardRepositoryEditInvalidatesOnGeneratedRoomWriter():Unit=runBlocking {checkBoundVineyardContextEdit(androidx.sqlite.driver.bundled.BundledSQLiteDriver())}
    @Test fun keyedVineyardRepositoryEditInvalidatesOnGeneratedRoomWriter():Unit=runBlocking {
        io.github.pasichdev.sealite.SealiteKey.raw(ByteArray(32){7}).use {key ->io.github.pasichdev.sealite.SealiteDriver(key).use {checkBoundVineyardContextEdit(it)}}
    }

    private suspend fun checkBoundBlockContextEdit(driver:androidx.sqlite.SQLiteDriver) {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-block-edit-${UUID.randomUUID()}");check(root.mkdirs())
            val database=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"edit.db").absolutePath),driver)
            try {
                val owner=database.userDao().insertUser(UserEntity(email="block-edit@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                val sessions=com.rncoding.testvineshield.core.data.disease_risk.riskTestSessionManager(owner)
                val mapper=com.rncoding.testvineshield.core.data.local.mappers.BlockMapper()
                val original=mapper.toDomain(assertNotNull(database.blockDao().getBlockById(100,100)))
                val repository=com.rncoding.testvineshield.core.data.repository.BlockRepositoryImpl(
                    database.blockDao(),mapper,database,sessions,com.rncoding.testvineshield.core.data.time.SystemAppClock()
                )
                val tx=RoomRiskSnapshotTransactions(database)
                tx.write {it.execute("UPDATE risk_alert_receipt SET evaluation_id=100")}
                val type=DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS
                val before=tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()}
                val metadata=repository.updateBlock(original.copy(name="renamed",area=null))
                assertIs<com.rncoding.testvineshield.core.domain.error.Result.Success<*>>(metadata,"Metadata update failed: $metadata")
                assertEquals(before,tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()})
                val date=kotlinx.datetime.LocalDate(2026,12,21)
                val stage=com.rncoding.testvineshield.core.domain.datamodels.enums.PhenologicalStage.HARVEST
                val edited=original.copy(name="edited",phenologicalStage=stage,stageObservedOn=date)
                val changed=repository.updateBlock(edited)
                assertIs<com.rncoding.testvineshield.core.domain.error.Result.Success<*>>(changed,"Stage update failed: $changed")
                val after=tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()}
                assertEquals(before.revision+1,after.revision)
                assertEquals(stage,database.blockDao().getStageObservation(100,100,date)?.stage)
                database.useReaderConnection {c ->
                    c.usePrepared("SELECT evaluation_id FROM risk_alert_receipt") {check(it.step());assertEquals(100L,it.getLong(0));assertFalse(it.step())}
                    c.usePrepared("SELECT count(*) FROM disease_risk_model_state WHERE block_id=100") {check(it.step());assertEquals(0L,it.getLong(0))}
                }
                assertIs<com.rncoding.testvineshield.core.domain.error.Result.Success<*>>(repository.updateBlock(edited.copy(phenologicalStage=null,stageObservedOn=null)))
                assertEquals(stage,database.blockDao().getStageObservation(100,100,date)?.stage)
                val permit=(sessions.issueOperationPermit(owner) as com.rncoding.testvineshield.core.domain.error.Result.Success).data
                sessions.clearSession();sessions.createSession(owner)
                val denied=withContext(com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext(permit,100)) {repository.updateBlock(edited.copy(name="must-not-save"))}
                assertEquals(com.rncoding.testvineshield.core.domain.error.AuthError.NoActiveSession,assertIs<com.rncoding.testvineshield.core.domain.error.Result.Error<*>>(denied).error)
                assertEquals("edited",database.blockDao().getBlockById(100,100)!!.name)
            } finally {database.close();check(root.deleteRecursively())}
        }
    }
    @Test fun blockRepositoryStageEditInvalidatesOnGeneratedRoomWriter():Unit=runBlocking {checkBoundBlockContextEdit(androidx.sqlite.driver.bundled.BundledSQLiteDriver())}
    @Test fun keyedBlockRepositoryStageEditInvalidatesOnGeneratedRoomWriter():Unit=runBlocking {
        io.github.pasichdev.sealite.SealiteKey.raw(ByteArray(32){7}).use {key ->io.github.pasichdev.sealite.SealiteDriver(key).use {checkBoundBlockContextEdit(it)}}
    }
    private suspend fun checkQueuedMonitoringAuthority(driver:androidx.sqlite.SQLiteDriver,operation:String) {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-monitoring-queue-${UUID.randomUUID()}");check(root.mkdirs())
            val database=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"queue.db").absolutePath),driver)
            try {
                val owner=database.userDao().insertUser(UserEntity(email="monitoring-queue@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                com.rncoding.testvineshield.core.data.local.database.seed.DiseaseCatalogueSeeder(database).seed()
                val sessions=com.rncoding.testvineshield.core.data.disease_risk.riskTestSessionManager(owner)
                val gate=DiseaseRiskEvaluationCoordinator()
                val repository=DiseaseRiskMonitoringConfigurationRepositoryImpl(database.diseaseRiskMonitoringConfigurationDao(),gate,database,sessions,com.rncoding.testvineshield.core.data.time.SystemAppClock())
                val original=repository.getEnabledConfigurationsForVineyard(100).single()
                val tx=RoomRiskSnapshotTransactions(database)
                val before=tx.read {RiskInputGapStore.observe(it,owner,100,100,100,original.modelType)}
                coroutineScope {
                    val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
                    val holder=async {gate.withExclusiveEvaluation {entered.complete(Unit);release.await()}};entered.await()
                    val queued=async(start=CoroutineStart.UNDISPATCHED) {
                        runCatching {when(operation) {
                            "save" ->repository.saveConfiguration(original.copy(enabled=false))
                            "delete" ->repository.deleteConfiguration(100,100,100,original.modelType)
                            "draft" ->repository.saveBotrytisDraft(owner,100,100,kotlinx.datetime.LocalDate(2026,12,21))
                            else ->error("fixture operation")
                        }}
                    }
                    try {
                        // Logout must not be blocked by an edit waiting for the evaluation gate.
                        withTimeout(10_000) {sessions.clearSession();sessions.createSession(owner)}
                    } finally {release.complete(Unit)}
                    holder.await()
                    assertIs<IllegalStateException>(queued.await().exceptionOrNull(),"Queued $operation renewed session authority")
                }
                assertEquals(original,repository.getConfiguration(100,100,100,original.modelType))
                assertEquals(before,tx.read {RiskInputGapStore.observe(it,owner,100,100,100,original.modelType)})
                database.useReaderConnection {c ->
                    c.usePrepared("SELECT count(*) FROM disease_risk_monitoring_configuration") {check(it.step());assertEquals(1L,it.getLong(0))}
                    c.usePrepared("SELECT count(*) FROM disease_risk_evaluation") {check(it.step());assertEquals(1L,it.getLong(0))}
                    c.usePrepared("SELECT count(*) FROM risk_alert_receipt") {check(it.step());assertEquals(1L,it.getLong(0))}
                }
                // A genuinely new invocation from the later session remains usable.
                when(operation) {
                    "save" -> {repository.saveConfiguration(original.copy(enabled=false));assertFalse(repository.getConfiguration(100,100,100,original.modelType)!!.enabled)}
                    "delete" -> {repository.deleteConfiguration(100,100,100,original.modelType);assertNull(repository.getConfiguration(100,100,100,original.modelType))}
                    "draft" ->assertEquals(MonitoringDraftSaveOutcome.SAVED,repository.saveBotrytisDraft(owner,100,100,kotlinx.datetime.LocalDate(2026,12,21)))
                }
            } finally {database.close();check(root.deleteRecursively())}
        }
    }
    @Test fun queuedMonitoringSaveCannotAdoptReloginOnGeneratedRoom():Unit=runBlocking {checkQueuedMonitoringAuthority(androidx.sqlite.driver.bundled.BundledSQLiteDriver(),"save")}
    @Test fun queuedMonitoringDeleteCannotAdoptReloginOnGeneratedRoom():Unit=runBlocking {checkQueuedMonitoringAuthority(androidx.sqlite.driver.bundled.BundledSQLiteDriver(),"delete")}
    @Test fun queuedMonitoringDraftCannotAdoptReloginOnGeneratedRoom():Unit=runBlocking {checkQueuedMonitoringAuthority(androidx.sqlite.driver.bundled.BundledSQLiteDriver(),"draft")}
    private suspend fun keyedQueuedMonitoring(operation:String) {
        io.github.pasichdev.sealite.SealiteKey.raw(ByteArray(32){7}).use {key ->io.github.pasichdev.sealite.SealiteDriver(key).use {checkQueuedMonitoringAuthority(it,operation)}}
    }
    @Test fun keyedQueuedMonitoringSaveCannotAdoptReloginOnGeneratedRoom():Unit=runBlocking {keyedQueuedMonitoring("save")}
    @Test fun keyedQueuedMonitoringDeleteCannotAdoptReloginOnGeneratedRoom():Unit=runBlocking {keyedQueuedMonitoring("delete")}
    @Test fun keyedQueuedMonitoringDraftCannotAdoptReloginOnGeneratedRoom():Unit=runBlocking {keyedQueuedMonitoring("draft")}
    private suspend fun checkBoundOccurrenceEdit(driver:androidx.sqlite.SQLiteDriver,statusEdit:Boolean) {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-occurrence-edit-${UUID.randomUUID()}");check(root.mkdirs())
            val database=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"edit.db").absolutePath),driver)
            try {
                val owner=database.userDao().insertUser(UserEntity(email="occurrence-edit@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                val sessions=com.rncoding.testvineshield.core.data.disease_risk.riskTestSessionManager(owner)
                val gate=DiseaseRiskEvaluationCoordinator()
                val catalogue=com.rncoding.testvineshield.core.data.repository.WorkspaceCatalogueRepositoryImpl(database,
                    object:com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserSource {
                        private val user=com.rncoding.testvineshield.core.domain.datamodels.UserDomainModel(owner,"occurrence-edit@example.invalid")
                        override fun currentUserOrNull()=user
                        override fun observeUser()=kotlinx.coroutines.flow.flowOf(user)
                    },com.rncoding.testvineshield.core.data.local.mappers.DiseaseMapper(),com.rncoding.testvineshield.core.data.local.mappers.SymptomMapper())
                val repository=com.rncoding.testvineshield.core.data.repository.DiseaseRepositoryImpl(
                    database.diseaseDao(),database.diseaseOccurrenceDao(),database.symptomDao(),database.diseaseAlertDao(),
                    com.rncoding.testvineshield.core.data.local.mappers.DiseaseMapper(),com.rncoding.testvineshield.core.data.local.mappers.DiseaseOccurrenceMapper(),
                    com.rncoding.testvineshield.core.data.local.mappers.SymptomMapper(),com.rncoding.testvineshield.core.data.local.mappers.DiseaseAlertMapper(),
                    catalogue,database,sessions,com.rncoding.testvineshield.core.data.time.SystemAppClock(),gate)
                val dao=database.diseaseOccurrenceDao()
                // The shared backup fixture deliberately leaves nullable block_id unassigned.
                // This scenario exercises a block-scoped edit, so establish that parent explicitly.
                val seeded=assertNotNull(dao.getDiseaseOccurrenceById(100))
                assertNull(seeded.blockId,"Shared backup fixture should begin with an unassigned occurrence")
                dao.upsertOccurrence(seeded.copy(blockId=100L))
                val original=assertNotNull(dao.getDiseaseOccurrenceById(100))
                assertEquals(100L,original.vineyardId,"Occurrence fixture vineyard mismatch")
                assertEquals(100L,original.blockId,"Occurrence fixture must belong to the edited block")
                val tx=RoomRiskSnapshotTransactions(database);val type=DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS
                tx.write {it.execute("UPDATE risk_alert_receipt SET evaluation_id=100")}
                val before=tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()}
                val metadata=repository.updateOwnedBlockOccurrenceDetails(owner,100,100,100,original.updatedAt,original.observedAt,original.severity,"notes only",original.updatedAt+10)
                assertTrue(assertIs<com.rncoding.testvineshield.core.domain.error.Result.Success<Boolean>>(metadata,"Metadata edit failed: $metadata").data,
                    "Assigned block occurrence metadata update affected no row")
                assertEquals(before,tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()})
                val ready=assertNotNull(dao.getDiseaseOccurrenceById(100));assertEquals("notes only",ready.notes)
                suspend fun edit():com.rncoding.testvineshield.core.domain.error.Result<Boolean,com.rncoding.testvineshield.core.domain.error.AppError> = if(statusEdit)
                    repository.updateOwnedBlockOccurrenceStatus(owner,100,100,100,ready.updatedAt,com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.RESOLVED,LocalDate(2026,12,21),ready.updatedAt+20)
                    else repository.updateOwnedBlockOccurrenceDetails(owner,100,100,100,ready.updatedAt,ready.observedAt,60,"evidence edited",ready.updatedAt+20)
                coroutineScope {
                    val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
                    val holder=async {gate.withExclusiveEvaluation {entered.complete(Unit);release.await()}};entered.await()
                    val queued=async(start=CoroutineStart.UNDISPATCHED){edit()}
                    try {withTimeout(10_000){sessions.clearSession();sessions.createSession(owner)}} finally {release.complete(Unit)}
                    holder.await()
                    assertEquals(com.rncoding.testvineshield.core.domain.error.AuthError.NoActiveSession,assertIs<com.rncoding.testvineshield.core.domain.error.Result.Error<*>>(queued.await()).error)
                }
                assertEquals(ready,dao.getDiseaseOccurrenceById(100))
                val changed=edit()
                assertTrue(assertIs<com.rncoding.testvineshield.core.domain.error.Result.Success<Boolean>>(changed,"Evidence edit failed: $changed").data,
                    "Current block occurrence evidence update affected no row")
                val after=tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()}
                assertEquals(before.revision+1,after.revision)
                // Replaying the same expected revision must not alter either source or journal.
                assertFalse(assertIs<com.rncoding.testvineshield.core.domain.error.Result.Success<Boolean>>(edit()).data)
                assertEquals(after,tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()})
                val saved=assertNotNull(dao.getDiseaseOccurrenceById(100))
                if(statusEdit)assertEquals(com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.RESOLVED,saved.status) else assertEquals(60,saved.severity)
                database.useReaderConnection {c ->
                    c.usePrepared("SELECT count(*) FROM disease_risk_model_state WHERE vineyard_id=100 AND block_id=100 AND disease_id=100") {check(it.step());assertEquals(0L,it.getLong(0))}
                    c.usePrepared("SELECT evaluation_id FROM risk_alert_receipt") {check(it.step());assertEquals(100L,it.getLong(0));assertFalse(it.step())}
                    c.usePrepared("SELECT count(*) FROM disease_risk_evaluation") {check(it.step());assertEquals(1L,it.getLong(0))}
                }
            } finally {database.close();check(root.deleteRecursively())}
        }
    }
    @Test fun occurrenceDetailsInvalidateOnGeneratedRoomWriter():Unit=runBlocking {checkBoundOccurrenceEdit(androidx.sqlite.driver.bundled.BundledSQLiteDriver(),false)}
    @Test fun occurrenceStatusInvalidatesOnGeneratedRoomWriter():Unit=runBlocking {checkBoundOccurrenceEdit(androidx.sqlite.driver.bundled.BundledSQLiteDriver(),true)}
    private suspend fun keyedOccurrenceEdit(status:Boolean) {
        io.github.pasichdev.sealite.SealiteKey.raw(ByteArray(32){7}).use {key ->io.github.pasichdev.sealite.SealiteDriver(key).use {checkBoundOccurrenceEdit(it,status)}}
    }
    @Test fun keyedOccurrenceDetailsInvalidateOnGeneratedRoomWriter():Unit=runBlocking {keyedOccurrenceEdit(false)}
    @Test fun keyedOccurrenceStatusInvalidatesOnGeneratedRoomWriter():Unit=runBlocking {keyedOccurrenceEdit(true)}
    private suspend fun checkBoundOccurrenceCreation(driver:androidx.sqlite.SQLiteDriver,active:Boolean) {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-occurrence-create-${UUID.randomUUID()}");check(root.mkdirs())
            val database=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"create.db").absolutePath),driver)
            try {
                val owner=database.userDao().insertUser(UserEntity(email="occurrence-create@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                val sessions=com.rncoding.testvineshield.core.data.disease_risk.riskTestSessionManager(owner)
                val gate=DiseaseRiskEvaluationCoordinator()
                val catalogue=com.rncoding.testvineshield.core.data.repository.WorkspaceCatalogueRepositoryImpl(database,
                    object:com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserSource {
                        private val user=com.rncoding.testvineshield.core.domain.datamodels.UserDomainModel(owner,"occurrence-create@example.invalid")
                        override fun currentUserOrNull()=user
                        override fun observeUser()=kotlinx.coroutines.flow.flowOf(user)
                    },com.rncoding.testvineshield.core.data.local.mappers.DiseaseMapper(),com.rncoding.testvineshield.core.data.local.mappers.SymptomMapper())
                val repository=com.rncoding.testvineshield.core.data.repository.DiseaseRepositoryImpl(
                    database.diseaseDao(),database.diseaseOccurrenceDao(),database.symptomDao(),database.diseaseAlertDao(),
                    com.rncoding.testvineshield.core.data.local.mappers.DiseaseMapper(),com.rncoding.testvineshield.core.data.local.mappers.DiseaseOccurrenceMapper(),
                    com.rncoding.testvineshield.core.data.local.mappers.SymptomMapper(),com.rncoding.testvineshield.core.data.local.mappers.DiseaseAlertMapper(),
                    catalogue,database,sessions,com.rncoding.testvineshield.core.data.time.SystemAppClock(),gate)
                val dao=database.diseaseOccurrenceDao();val existing=assertNotNull(dao.getDiseaseOccurrenceById(100))
                assertNull(existing.blockId,"The backup fixture's existing occurrence remains unassigned")
                assertNotNull(database.blockDao().getBlockById(100,100),"Creation target block must exist")
                val now=com.rncoding.testvineshield.core.data.time.SystemAppClock().nowMillis()
                val value=com.rncoding.testvineshield.core.domain.datamodels.DiseaseOccurrenceDomainModel(0,100,100,100,LocalDate(2026,12,1),50,
                    if(active)com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.ACTIVE else com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.MONITORING,
                    null,now,now,"new occurrence 🍇")
                val tx=RoomRiskSnapshotTransactions(database);val type=DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS
                tx.write {it.execute("UPDATE risk_alert_receipt SET evaluation_id=100")}
                val before=tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()}
                val unavailable=repository.createOwnedBlockOccurrence(owner,value.copy(blockId=999))
                assertNull(assertIs<com.rncoding.testvineshield.core.domain.error.Result.Success<Long?>>(unavailable,"Unavailable scope failed unexpectedly: $unavailable").data)
                coroutineScope {
                    val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
                    val holder=async {gate.withExclusiveEvaluation {entered.complete(Unit);release.await()}};entered.await()
                    val queued=async(start=CoroutineStart.UNDISPATCHED){repository.createOwnedBlockOccurrence(owner,value)}
                    try {withTimeout(10_000){sessions.clearSession();sessions.createSession(owner)}} finally {release.complete(Unit)}
                    holder.await()
                    assertEquals(com.rncoding.testvineshield.core.domain.error.AuthError.NoActiveSession,assertIs<com.rncoding.testvineshield.core.domain.error.Result.Error<*>>(queued.await()).error)
                }
                assertEquals(existing,dao.getDiseaseOccurrenceById(100))
                assertEquals(before,tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()})
                database.useReaderConnection {c ->c.usePrepared("SELECT count(*) FROM disease_occurrence") {check(it.step());assertEquals(1L,it.getLong(0))}}
                val created=repository.createOwnedBlockOccurrence(owner,value)
                val id=assertNotNull(assertIs<com.rncoding.testvineshield.core.domain.error.Result.Success<Long?>>(created,"Current occurrence creation failed: $created").data)
                assertTrue(id>100,"Generated identity must not reuse the existing occurrence")
                assertEquals(value.copy(occurrenceId=id),com.rncoding.testvineshield.core.data.local.mappers.DiseaseOccurrenceMapper().toDomain(assertNotNull(dao.getDiseaseOccurrenceById(id))))
                assertEquals(existing,dao.getDiseaseOccurrenceById(100),"Creation must not assign or overwrite the old unassigned row")
                val after=tx.read {RiskInputGapStore.observe(it,owner,100,100,100,type).single()}
                if(active)assertEquals(before.revision+1,after.revision) else assertEquals(before,after)
                database.useReaderConnection {c ->
                    c.usePrepared("SELECT count(*) FROM disease_occurrence") {check(it.step());assertEquals(2L,it.getLong(0))}
                    c.usePrepared("SELECT count(*) FROM disease_risk_model_state WHERE vineyard_id=100 AND block_id=100 AND disease_id=100") {check(it.step());assertEquals(if(active)0L else 1L,it.getLong(0))}
                    c.usePrepared("SELECT evaluation_id FROM risk_alert_receipt") {check(it.step());assertEquals(100L,it.getLong(0));assertFalse(it.step())}
                    c.usePrepared("SELECT count(*) FROM disease_risk_evaluation") {check(it.step());assertEquals(1L,it.getLong(0))}
                }
            } finally {database.close();check(root.deleteRecursively())}
        }
    }
    @Test fun activeOccurrenceCreationInvalidatesOnGeneratedRoomWriter():Unit=runBlocking {checkBoundOccurrenceCreation(androidx.sqlite.driver.bundled.BundledSQLiteDriver(),true)}
    @Test fun inactiveOccurrenceCreationPreservesClaimsOnGeneratedRoomWriter():Unit=runBlocking {checkBoundOccurrenceCreation(androidx.sqlite.driver.bundled.BundledSQLiteDriver(),false)}
    private suspend fun keyedOccurrenceCreation(active:Boolean) {
        io.github.pasichdev.sealite.SealiteKey.raw(ByteArray(32){7}).use {key ->io.github.pasichdev.sealite.SealiteDriver(key).use {checkBoundOccurrenceCreation(it,active)}}
    }
    @Test fun keyedActiveOccurrenceCreationInvalidatesOnGeneratedRoomWriter():Unit=runBlocking {keyedOccurrenceCreation(true)}
    @Test fun keyedInactiveOccurrenceCreationPreservesClaimsOnGeneratedRoomWriter():Unit=runBlocking {keyedOccurrenceCreation(false)}

    private suspend fun checkBoundSymptomWrites(driver:androidx.sqlite.SQLiteDriver,custom:Boolean,inactive:Boolean=false) {
        withContext(Dispatchers.IO) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val root=File(context.cacheDir,"room-symptom-write-${UUID.randomUUID()}");check(root.mkdirs())
            val database=buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,File(root,"symptom.db").absolutePath),driver)
            try {
                val owner=database.userDao().insertUser(UserEntity(email="symptom@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
                seedProtectedRestoreGraph(database,owner)
                val sessions=com.rncoding.testvineshield.core.data.disease_risk.riskTestSessionManager(owner)
                val gate=DiseaseRiskEvaluationCoordinator()
                val clock=com.rncoding.testvineshield.core.data.time.SystemAppClock()
                val users=object:com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserSource {
                    private val user=com.rncoding.testvineshield.core.domain.datamodels.UserDomainModel(owner,"symptom@example.invalid")
                    override fun currentUserOrNull()=user
                    override fun observeUser()=kotlinx.coroutines.flow.flowOf(user)
                }
                val catalogue=com.rncoding.testvineshield.core.data.repository.WorkspaceCatalogueRepositoryImpl(database,users,
                    com.rncoding.testvineshield.core.data.local.mappers.DiseaseMapper(),com.rncoding.testvineshield.core.data.local.mappers.SymptomMapper())
                val repository=com.rncoding.testvineshield.core.data.repository.DiseaseRepositoryImpl(
                    database.diseaseDao(),database.diseaseOccurrenceDao(),database.symptomDao(),database.diseaseAlertDao(),
                    com.rncoding.testvineshield.core.data.local.mappers.DiseaseMapper(),com.rncoding.testvineshield.core.data.local.mappers.DiseaseOccurrenceMapper(),
                    com.rncoding.testvineshield.core.data.local.mappers.SymptomMapper(),com.rncoding.testvineshield.core.data.local.mappers.DiseaseAlertMapper(),
                    catalogue,database,sessions,clock,gate)
                val customRepository=com.rncoding.testvineshield.core.data.repository.CatalogueSymptomRepositoryImpl(database,users,sessions,clock,gate)
                val dao=database.diseaseOccurrenceDao();val existing=assertNotNull(dao.getDiseaseOccurrenceById(100))
                assertNull(existing.blockId,"The generic backup fixture starts unassigned")
                val status=if(inactive)com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.MONITORING else com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus.ACTIVE
                val disease=if(custom)101L else 100L
                dao.upsertOccurrence(existing.copy(diseaseId=disease,blockId=100,status=status,curedAt=null,observedAt=LocalDate(2026,12,1)))
                val parent=assertNotNull(dao.getDiseaseOccurrenceById(100));assertEquals(100L,parent.blockId)
                val tx=RoomRiskSnapshotTransactions(database);val type=DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS
                val kind=com.rncoding.testvineshield.core.domain.datamodels.ReferenceSymptom.POWDERY_LEAF_PATCH
                tx.write {sql ->
                    sql.execute("DELETE FROM occurrence_symptom_cross_ref WHERE occurrence_id=100")
                    sql.execute("UPDATE risk_alert_receipt SET evaluation_id=100")
                    if(custom) {
                        // Use the fixture's real private disease; built-in scope is immutable.
                        sql.execute("INSERT OR IGNORE INTO disease_symptom_cross_ref(disease_id,symptom_id) VALUES(101,100)")
                        for(table in listOf("disease_risk_monitoring_configuration","disease_risk_model_state")) {
                            val columns=com.rncoding.testvineshield.core.data.backup.BackupTablePolicy.tables.single {it.name==table}.columns
                            val values=columns.joinToString(",") {if(it=="disease_id")"101" else it}
                            sql.execute("INSERT INTO $table (${columns.joinToString(",")}) SELECT $values FROM $table WHERE disease_id=100")
                        }
                        val scope=com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertScope(owner,100,100,101,type,
                            "UC_DAVIS_GUBLER_THOMAS_HOURLY_REVISED_V2","a".repeat(64),"original-generation")
                        val assessment=assess(evidence(scope=scope,event=DiseaseRiskEvent.CONIDIAL_RISK_UPDATED))
                        val state=com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertLifecycle.apply(null,assessment,null).state
                        val episode=checkNotNull(state.episode)
                        sql.execute("INSERT INTO risk_alert_stream VALUES(?1,?2,100,100,101,1,?3,?4)",scope.canonicalKey,owner,assessment.canonicalKey,RiskAlertJournalCodec.encodeState(state))
                        sql.execute("INSERT INTO risk_alert_receipt VALUES(?1,?2,?3,?4,0,86400000,?5,'captured-input',NULL)",scope.canonicalKey,assessment.canonicalKey,assessment.evidence.canonicalKey,assessment.evidence.inputFingerprint,RiskAlertJournalCodec.encodeAssessment(assessment))
                        sql.execute("INSERT INTO risk_alert_episode VALUES(?1,1,1,?2,?3)",scope.canonicalKey,episode.status.name,RiskAlertJournalCodec.encodeEpisode(episode))
                        sql.execute("INSERT INTO risk_alert_audit VALUES(2,?1,?2,123,'CREATED',?3,1)",scope.canonicalKey,owner,assessment.canonicalKey)
                    }
                }
                val before=tx.read {RiskInputGapStore.observe(it,owner,100,100,disease,type).single()}
                val date=LocalDate(2026,12,1)
                val model=com.rncoding.testvineshield.core.domain.datamodels.BlockDiseaseObservation(100,"Disease",date,parent.severity,status,null,null,parent.updatedAt,if(custom)null else kind.diseaseCode,diseaseId=disease,isPredefined=!custom)
                suspend fun insert():com.rncoding.testvineshield.core.domain.error.Result<*,com.rncoding.testvineshield.core.domain.error.AppError> = if(custom)
                    customRepository.save(owner,100,100,model,100,null,date,"symptom 🍇")
                    else repository.recordOwnedReferenceSymptom(owner,100,100,100,parent.updatedAt,date,"symptom 🍇",kind)
                coroutineScope {
                    val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
                    val holder=async {gate.withExclusiveEvaluation {entered.complete(Unit);release.await()}};entered.await()
                    val queued=async(start=CoroutineStart.UNDISPATCHED){insert()}
                    try {withTimeout(10_000){sessions.clearSession();sessions.createSession(owner)}} finally {release.complete(Unit)}
                    holder.await();assertEquals(com.rncoding.testvineshield.core.domain.error.AuthError.NoActiveSession,assertIs<com.rncoding.testvineshield.core.domain.error.Result.Error<*>>(queued.await()).error)
                }
                assertEquals(before,tx.read {RiskInputGapStore.observe(it,owner,100,100,disease,type).single()})
                assertIs<com.rncoding.testvineshield.core.domain.error.Result.Success<*>>(insert())
                val inserted=tx.read {RiskInputGapStore.observe(it,owner,100,100,disease,type).single()}
                if(inactive)assertEquals(before,inserted) else assertEquals(before.revision+1,inserted.revision)
                val symptomId=if(custom)100L else assertNotNull(dao.findReferenceSymptomId(kind.code))
                val recorded=assertNotNull(dao.recordedSymptom(100,symptomId,date));assertEquals("symptom 🍇",recorded.notes)
                if(custom)assertIs<com.rncoding.testvineshield.core.domain.error.Result.Success<Unit>>(customRepository.save(owner,100,100,model,symptomId,com.rncoding.testvineshield.core.domain.datamodels.RecordedCatalogueSymptom(100,symptomId,"Sign",date,recorded.notes),date,"edited"))
                else assertEquals(com.rncoding.testvineshield.core.domain.error.Result.Success(true),repository.updateOwnedReferenceSymptom(owner,100,100,100,parent.updatedAt,symptomId,date,recorded.notes,date,"edited"))
                val edited=assertNotNull(dao.recordedSymptom(100,symptomId,date));assertEquals("edited",edited.notes)
                if(custom)assertIs<com.rncoding.testvineshield.core.domain.error.Result.Success<Unit>>(customRepository.remove(owner,100,100,model,com.rncoding.testvineshield.core.domain.datamodels.RecordedCatalogueSymptom(100,symptomId,"Sign",date,edited.notes)))
                else assertEquals(com.rncoding.testvineshield.core.domain.error.Result.Success(true),repository.removeOwnedReferenceSymptom(owner,100,100,100,parent.updatedAt,symptomId,date,edited.notes))
                assertNull(dao.recordedSymptom(100,symptomId,date))
                database.useReaderConnection {c ->
                    c.usePrepared("SELECT count(*) FROM disease_risk_model_state WHERE vineyard_id=100 AND block_id=100 AND disease_id=$disease") {check(it.step());assertEquals(if(inactive)1L else 0L,it.getLong(0))}
                    c.usePrepared("SELECT evaluation_id FROM risk_alert_receipt WHERE evaluation_id IS NOT NULL") {check(it.step());assertEquals(100L,it.getLong(0))}
                    c.usePrepared("SELECT count(*) FROM disease_risk_evaluation") {check(it.step());assertEquals(1L,it.getLong(0))}
                }
            } finally {database.close();check(root.deleteRecursively())}
        }
    }
    @Test fun referenceSymptomWritesUseGeneratedRoomWriter():Unit=runBlocking {checkBoundSymptomWrites(androidx.sqlite.driver.bundled.BundledSQLiteDriver(),false)}
    @Test fun catalogueSymptomWritesUseGeneratedRoomWriter():Unit=runBlocking {checkBoundSymptomWrites(androidx.sqlite.driver.bundled.BundledSQLiteDriver(),true)}
    @Test fun inactiveSymptomWritesPreserveClaimsOnGeneratedRoomWriter():Unit=runBlocking {checkBoundSymptomWrites(androidx.sqlite.driver.bundled.BundledSQLiteDriver(),false,true)}
    private suspend fun keyedSymptomWrites(custom:Boolean,inactive:Boolean=false) {
        io.github.pasichdev.sealite.SealiteKey.raw(ByteArray(32){7}).use {key ->io.github.pasichdev.sealite.SealiteDriver(key).use {checkBoundSymptomWrites(it,custom,inactive)}}
    }
    @Test fun keyedReferenceSymptomWritesUseGeneratedRoomWriter():Unit=runBlocking {keyedSymptomWrites(false)}
    @Test fun keyedCatalogueSymptomWritesUseGeneratedRoomWriter():Unit=runBlocking {keyedSymptomWrites(true)}
    @Test fun keyedInactiveSymptomWritesPreserveClaimsOnGeneratedRoomWriter():Unit=runBlocking {keyedSymptomWrites(false,true)}
}

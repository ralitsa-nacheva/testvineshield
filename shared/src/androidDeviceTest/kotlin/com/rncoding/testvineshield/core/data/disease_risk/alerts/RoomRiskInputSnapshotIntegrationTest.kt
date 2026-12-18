package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.room.*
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
                    DiseaseRiskMonitoringConfigurationRepositoryImpl(database.diseaseRiskMonitoringConfigurationDao(),DiseaseRiskEvaluationCoordinator()),
                    DefaultDiseaseRiskVineyardContextProvider(database.vineyardDao()),DefaultDiseaseRiskWeatherWindowPolicy(),weather,
                    DefaultDiseaseRiskHostContextProvider(database.blockDao(),database.diseaseOccurrenceDao()))
                val sessions=com.rncoding.testvineshield.core.data.disease_risk.riskTestSessionManager(owner)
                val model=PowderyMildewUcDavisDiseaseRiskModel()
                val snapshots=SessionBoundDiseaseRiskInputSnapshots(database,RoomDiseaseRiskInputSnapshots(database,factory,persistence,codec),sessions,DiseaseRiskModelRegistry(listOf(model)),com.rncoding.testvineshield.core.data.time.SystemAppClock(),AndroidRiskAlertSha256)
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
                        database.useReaderConnection {sql ->sql.usePrepared("SELECT a.outcome,a.evaluation_id,r.evaluation_id FROM risk_alert_attempt a JOIN risk_alert_receipt r ON r.evaluation_id=a.evaluation_id") {row ->check(row.step());assertEquals("COMMITTED",row.getText(0));assertEquals(row.getLong(1),row.getLong(2));assertFalse(row.step())}}
                        val beforeLogout=snapshots.capture(model,100,100,100,time)
                        sessions.clearSession()
                        assertFalse(snapshots.commit(beforeLogout,model.evaluate(freshInput,null,time)))
                    } finally { release.complete(Unit);pending.cancelAndJoin() }
                }
            } finally { database.close();check(root.deleteRecursively()) }
        }
    }
}

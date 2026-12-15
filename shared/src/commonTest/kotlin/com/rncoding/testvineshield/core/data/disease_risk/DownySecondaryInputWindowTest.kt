package com.rncoding.testvineshield.core.data.disease_risk

import com.rncoding.testvineshield.core.domain.disease_risk.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.time.Instant
import kotlin.test.*

class DownySecondaryInputWindowTest {
    private class Fixture {
        val configuration = DiseaseRiskMonitoringConfiguration(2, 3, 1,
            DiseaseRiskModelType.DOWNY_MILDEW_SECONDARY, LocalDate(2026, 6, 15))
        var weatherReads = 0
        var hostReads = 0
        var requestedWindow: DiseaseRiskWeatherWindow? = null
        var omitLastHour = false
        private val repository = object : DiseaseRiskMonitoringConfigurationRepository {
            override suspend fun getConfiguration(vineyardId: Long, blockId: Long, diseaseId: Long,
                modelType: DiseaseRiskModelType) = configuration
            override suspend fun saveConfiguration(configuration: DiseaseRiskMonitoringConfiguration) = error("Unexpected save")
            override suspend fun deleteConfiguration(vineyardId: Long, blockId: Long, diseaseId: Long,
                modelType: DiseaseRiskModelType) = error("Unexpected delete")
            override suspend fun getEnabledConfigurationsForVineyard(vineyardId: Long) = error("Unexpected list")
            override fun observeConfigurationsForVineyard(vineyardId: Long): Flow<List<DiseaseRiskMonitoringConfiguration>> = error("Unexpected observation")
            override suspend fun saveBotrytisDraft(ownerId: Long, vineyardId: Long, blockId: Long,
                startDate: LocalDate): MonitoringDraftSaveOutcome = error("Unexpected draft")
        }
        val factory = DiseaseRiskInputFactoryImpl(repository,
            object : DiseaseRiskVineyardContextProvider {
                override suspend fun getTimeZone(vineyardId: Long) = "UTC"
            }, DefaultDiseaseRiskWeatherWindowPolicy(),
            object : DiseaseRiskWeatherProvider {
                override suspend fun getHistoricalWeather(vineyardId: Long, startTimestamp: Long,
                    endTimestamp: Long): List<DiseaseRiskWeatherPoint> {
                    weatherReads++
                    requestedWindow = DiseaseRiskWeatherWindow(startTimestamp, endTimestamp)
                    val count = ((endTimestamp - startTimestamp) / 3_600_000L).toInt() - if (omitLastHour) 1 else 0
                    return List(count) { DiseaseRiskWeatherPoint(startTimestamp + it * 3_600_000L,
                        15.0, 99.0, null, null, null, null, null, false) }
                }
            }, object : DiseaseRiskHostContextProvider {
                override suspend fun getHostContext(vineyardId: Long, blockId: Long, diseaseId: Long,
                    stageDate: LocalDate?): DiseaseRiskHostContext {
                    hostReads++
                    return DiseaseRiskHostContext(null, null, emptyList())
                }
            })
        suspend fun input(now: String) = factory.createInput(DiseaseRiskModelType.DOWNY_MILDEW_SECONDARY,
            1, 2, 3, Instant.parse(now).toEpochMilliseconds(), null)
    }

    @Test fun warmupSkipsBeforeWeatherOrHostReads() = runTest {
        val fixture = Fixture()
        assertEquals(DiseaseRiskInputResult.NoNewWeather, fixture.input("2026-06-15T12:00:00Z"))
        assertEquals(0, fixture.weatherReads)
        assertEquals(0, fixture.hostReads)
    }
    @Test fun firstEligibleInputUsesOnlyCompleteHoursAfterStart() = runTest {
        val fixture = Fixture()
        val result = assertIs<DiseaseRiskInputResult.Success>(fixture.input("2026-06-16T00:30:00Z"))
        assertEquals(24, result.input.hourlyWeather.size)
        assertEquals(Instant.parse("2026-06-15T00:00:00Z").toEpochMilliseconds(), result.input.hourlyWeather.first().timestamp)
        assertEquals(Instant.parse("2026-06-16T00:00:00Z").toEpochMilliseconds(), fixture.requestedWindow?.endTimestamp)
        assertEquals(1, fixture.weatherReads)
        assertEquals(1, fixture.hostReads)
    }
    @Test fun incompleteWeatherDoesNotReachHostEvidence() = runTest {
        val fixture = Fixture().apply { omitLastHour = true }
        assertIs<DiseaseRiskInputResult.InsufficientWeather>(fixture.input("2026-06-16T00:30:00Z"))
        assertEquals(1, fixture.weatherReads)
        assertEquals(0, fixture.hostReads)
    }
}

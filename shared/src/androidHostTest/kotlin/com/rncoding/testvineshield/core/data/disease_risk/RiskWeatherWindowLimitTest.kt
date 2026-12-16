package com.rncoding.testvineshield.core.data.disease_risk

import com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheDao
import com.rncoding.testvineshield.core.data.local.database.entities.WeatherHistoryEntity
import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.disease_risk.wetness.*
import java.lang.reflect.Proxy
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** Pure host test: Java proxy DAO, no native SQLite driver or Room database initialization. */
class RiskWeatherWindowLimitTest {
    private var enriched=0
    private fun row()=WeatherHistoryEntity(weatherId=1L,vineyardId=2L,timestamp=0L,hourlyTemp2m=24.0,relativeHumidity2m=80.0,dewPoint2m=10.0,
        cloudCover=0.0,windSpeed10m=0.0,precipitation=0.0,rain=0.0,showers=0.0,snowfall=0.0,snowDepth=0.0,weatherCode=0,
        freezingLevelHeight=0.0,visibility=1.0,soilTemperature0cm=10.0,soilTemperature6cm=10.0,soilMoisture0to1cm=0.2,soilMoisture1to3cm=0.2,isDay=true)
    private fun provider(count:Int):DefaultDiseaseRiskWeatherProvider {
        val rows=List(count) { row() }
        val dao=Proxy.newProxyInstance(WeatherCacheDao::class.java.classLoader,arrayOf(WeatherCacheDao::class.java)) { _,method,_ ->
            check(method.name=="riskWindow");rows
        } as WeatherCacheDao
        return DefaultDiseaseRiskWeatherProvider(dao,DiseaseRiskWeatherEnricher(object : LeafWetnessEstimator {
            override fun estimate(weather:DiseaseRiskWeatherPoint):EnvironmentalMeasurement<Boolean> {
                enriched++;return EnvironmentalMeasurement(false,MeasurementSource.ESTIMATED,MeasurementConfidence.LOW)
            }
        }))
    }
    @Test fun oversizedWindowFailsBeforeEnrichmentInsteadOfUsingPartialRows()=runTest {
        assertFailsWith<IllegalArgumentException> { provider(50001).getHistoricalWeather(2,0,180_000_000_000) }
        assertEquals(0,enriched)
    }
    @Test fun ordinaryWindowStillMapsAndEnrichesActualValues()=runTest {
        val result=provider(1).getHistoricalWeather(2,0,3_600_000)
        assertEquals(1,result.size);assertEquals(24.0,result.single().temperatureCelsius)
        assertEquals(80.0,result.single().relativeHumidityPercent);assertEquals(1,enriched)
    }
}

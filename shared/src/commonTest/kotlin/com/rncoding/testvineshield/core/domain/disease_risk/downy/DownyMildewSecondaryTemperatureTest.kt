package com.rncoding.testvineshield.core.domain.disease_risk.downy

import com.rncoding.testvineshield.core.domain.disease_risk.*
import kotlin.test.*

class DownyMildewSecondaryTemperatureTest {
    private val calculator = DownyMildewSecondaryInfectionCalculator()
    private fun point(hour: Int, temperature: Double = 15.0, wet: Boolean? = true) =
        DiseaseRiskWeatherPoint(hour * 3_600_000L, temperature, 99.0, null, null, null, null,
            EnvironmentalMeasurement(wet, MeasurementSource.WEATHER_MODEL, MeasurementConfidence.MODERATE),
            hour >= 4)
    private fun evaluate(vararg tail: DiseaseRiskWeatherPoint) = calculator.evaluate(
        DownyMildewSecondaryInput(List(4) { point(it) } + tail, activeOilSpotsObserved = true))
    private fun assertUnknown(temperature: Double) {
        val result = evaluate(point(4, temperature))
        assertTrue(result.sporulationConditionsMet)
        assertNull(result.maximumWetDegreeHours)
        assertNull(result.wetnessThresholdMet)
        assertNull(result.infectionConditionsMet)
    }

    @Test fun positiveInfinityIsUnknown() = assertUnknown(Double.POSITIVE_INFINITY)
    @Test fun negativeInfinityIsUnknown() = assertUnknown(Double.NEGATIVE_INFINITY)
    @Test fun nanIsUnknown() = assertUnknown(Double.NaN)
    @Test fun finiteSumOverflowIsUnknown() {
        val result = evaluate(point(4, Double.MAX_VALUE), point(5, Double.MAX_VALUE))
        assertNull(result.maximumWetDegreeHours)
        assertNull(result.infectionConditionsMet)
    }
    @Test fun exactlyFortyFiveDegreeHoursQualifies() {
        val result = evaluate(point(4), point(5), point(6))
        assertEquals(45.0, result.maximumWetDegreeHours)
        assertEquals(true, result.infectionConditionsMet)
    }
    @Test fun belowFortyFiveDoesNotQualify() {
        assertEquals(false, evaluate(point(4), point(5), point(6, 14.99)).infectionConditionsMet)
    }
    @Test fun dryHourSeparatesWetRuns() {
        assertEquals(false, evaluate(point(4, 30.0), point(5, wet = false), point(6, 30.0)).infectionConditionsMet)
    }
    @Test fun missingWetnessRemainsUnknown() {
        assertNull(evaluate(point(4, wet = null)).infectionConditionsMet)
    }
    @Test fun invalidTemperatureOnKnownDryHourDoesNotCreateWetness() {
        val result = evaluate(point(4, Double.NaN, wet = false))
        assertNull(result.maximumWetDegreeHours)
        assertEquals(false, result.infectionConditionsMet)
    }
    @Test fun invalidWetHourCannotBeHiddenByAnotherQualifyingRun() {
        assertNull(evaluate(point(4), point(5), point(6), point(7, wet = false),
            point(8, Double.POSITIVE_INFINITY)).infectionConditionsMet)
    }
    @Test fun noPostSporulationWeatherRemainsUnknown() {
        assertNull(evaluate().infectionConditionsMet)
    }
    @Test fun gapAndDuplicateRemainUnknown() {
        assertNull(evaluate(point(5)).infectionConditionsMet)
        assertNull(evaluate(point(4), point(4)).infectionConditionsMet)
    }
}

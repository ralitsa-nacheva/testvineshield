package com.rncoding.testvineshield.core.domain.disease_risk.powdery

import com.rncoding.testvineshield.core.domain.disease_risk.*
import kotlin.test.*

class PowderyAscosporeEvidenceTest {
    private val calculator = PowderyMildewAscosporeCalculator()
    private val model = PowderyMildewAscosporeDiseaseRiskModel()
    private fun point(hour: Int, temperature: Double = 12.0, rain: Double? = 0.0, wet: Boolean? = true) =
        DiseaseRiskWeatherPoint(hour * 3_600_000L, temperature, null, null, rain, null, null,
            EnvironmentalMeasurement(wet, MeasurementSource.WEATHER_MODEL, MeasurementConfidence.MODERATE), null)
    private fun followingWetHours(count: Int) = listOf(point(0, rain = 2.5)) + List(count) { point(it + 1) }
    private fun calculate(hours: List<DiseaseRiskWeatherPoint>) = calculator.evaluate(PowderyMildewAscosporeInput(hours))
    private fun result(hours: List<DiseaseRiskWeatherPoint>) = model.evaluate(
        DiseaseRiskInput(1, 2, 3, "UTC", hours, emptyList(), DiseaseRiskHostContext(null, null, emptyList())), null, 86_400_000L).result

    @Test fun missingRainIsUnknownRatherThanZero() {
        val calculation = calculate(followingWetHours(12).mapIndexed { i, p -> if (i == 3) p.copy(precipitationMm = null) else p })
        assertNull(calculation.precipitationMm)
        assertNull(calculation.infectionConditionsMet)
    }
    @Test fun negativeRainIsUnknown() { assertNull(calculate(listOf(point(0, rain = -1.0))).infectionConditionsMet) }
    @Test fun nonfiniteRainIsUnknown() {
        for (rain in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertNull(calculate(listOf(point(0, rain = rain))).infectionConditionsMet)
        }
    }
    @Test fun nonfiniteTemperatureIsUnknown() {
        for (temperature in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertNull(calculate(listOf(point(0, temperature, 2.5))).infectionConditionsMet)
        }
    }
    @Test fun overflowingRainSumIsUnknown() {
        assertNull(calculate(listOf(point(0, rain = Double.MAX_VALUE), point(1, rain = Double.MAX_VALUE))).precipitationMm)
    }
    @Test fun overflowingWetMeanIsUnknownAndNeverExported() {
        val result = calculate(listOf(point(0, rain = 2.5), point(1, Double.MAX_VALUE), point(2, Double.MAX_VALUE)))
        assertTrue(result.releaseConditionsMet)
        assertNull(result.infectionConditionsMet)
        assertNull(result.wetPeriodMeanTemperatureCelsius)
    }
    @Test fun preReleaseWetnessCannotProveFollowingInfection() {
        val result = calculate(List(12) { point(it) } + point(12, rain = 2.5))
        assertTrue(result.releaseConditionsMet)
        assertNull(result.infectionConditionsMet)
        assertNull(result.longestWetPeriodHours)
    }
    @Test fun onlyHoursAfterTriggerCountTowardTwelve() {
        val result = calculate(List(8) { point(it) } + point(8, rain = 2.5) + List(4) { point(it + 9) })
        assertEquals(4, result.longestWetPeriodHours)
        assertEquals(false, result.infectionConditionsMet)
    }
    @Test fun triggerHourDoesNotCountAsACompleteFollowingWetHour() {
        assertEquals(false, calculate(followingWetHours(11)).infectionConditionsMet)
    }
    @Test fun twelveFollowingWetHoursQualifyInDocumentedVariant() {
        val result = calculate(followingWetHours(12))
        assertEquals(12, result.longestWetPeriodHours)
        assertEquals(true, result.infectionConditionsMet)
    }
    @Test fun warmthBeforeRainDoesNotEstablishWarmRelease() {
        val result = calculate(listOf(point(0, 12.0), point(1, 9.0, 2.5)) + List(12) { point(it + 2, 9.0) })
        assertFalse(result.releaseConditionsMet)
        assertEquals(false, result.infectionConditionsMet)
    }
    @Test fun splitRainAccumulatesBeforeWarmTrigger() {
        assertEquals(true, calculate(listOf(point(0, rain = 1.0), point(1, rain = 1.5)) + List(12) { point(it + 2) }).infectionConditionsMet)
    }
    @Test fun temperatureBoundsBelongToThisVariant() {
        for (temperature in listOf(10.0, 15.0)) {
            assertEquals(true, calculate(listOf(point(0, rain = 2.5)) + List(12) { point(it + 1, temperature) }).infectionConditionsMet)
        }
        assertEquals(false, calculate(listOf(point(0, rain = 2.5)) + List(12) { point(it + 1, 15.01) }).infectionConditionsMet)
    }
    @Test fun aDryHourSeparatesFollowingWetPeriods() {
        assertEquals(false, calculate(listOf(point(0, rain = 2.5)) + List(6) { point(it + 1) } +
            point(7, wet = false) + List(6) { point(it + 8) }).infectionConditionsMet)
    }
    @Test fun missingAndDuplicateTimestampsRemainUnknown() {
        assertNull(calculate(listOf(point(0, rain = 2.5), point(2))).infectionConditionsMet)
        assertNull(calculate(listOf(point(0, rain = 2.5), point(0))).infectionConditionsMet)
    }
    @Test fun unknownFollowingWetnessKeepsReleaseButNotInfection() {
        val result = calculate(followingWetHours(12).mapIndexed { i, p -> if (i == 3) p.copy(leafWetness = null) else p })
        assertTrue(result.releaseConditionsMet)
        assertNull(result.infectionConditionsMet)
    }
    @Test fun knownZeroRainDoesNotRequireWetnessToRuleOutRainTrigger() {
        assertEquals(false, calculate(List(13) { point(it, wet = null) }).infectionConditionsMet)
    }
    @Test fun unknownReleaseMapsToInsufficientWithoutEventOrNumericFactors() {
        val result = result(listOf(point(0, rain = null)))
        assertEquals(DiseaseRiskEvaluationStatus.INSUFFICIENT_DATA, result.evaluationStatus)
        assertNull(result.event)
        assertTrue(result.factors.isEmpty())
    }
    @Test fun releaseWithoutFollowingHoursMapsToInsufficientWithReleaseOnly() {
        val result = result(listOf(point(0, rain = 2.5)))
        assertEquals(DiseaseRiskEvaluationStatus.INSUFFICIENT_DATA, result.evaluationStatus)
        assertEquals(DiseaseRiskEvent.ASCOSPORE_RELEASE_CONDITIONS, result.event)
    }
    @Test fun linkedInputMapsToInfectionConditionsWithNewVersion() {
        val result = result(followingWetHours(12))
        assertEquals("POWDERY_ASCOSPORE_HOURLY_SUBSET_V2", result.modelVersion)
        assertEquals(DiseaseRiskEvaluationStatus.CALCULATED, result.evaluationStatus)
        assertEquals(DiseaseRiskEvent.ASCOSPORE_INFECTION_CONDITIONS, result.event)
    }
}

package com.rncoding.testvineshield.core.domain.disease_risk.botrytis

import com.rncoding.testvineshield.core.domain.datamodels.enums.PhenologicalStage
import com.rncoding.testvineshield.core.domain.disease_risk.*
import kotlin.test.*

class BotrytisInputScopeTest {
    private val calculator = BotrytisRiskCalculator()
    private fun weather(temperature: Double, count: Int = 2) = List(count + 2) { hour ->
        DiseaseRiskWeatherPoint(hour * 3_600_000L, temperature, null, null, null, null, null,
            EnvironmentalMeasurement(hour in 1..count, MeasurementSource.LOCAL_SENSOR, MeasurementConfidence.HIGH), null)
    }
    private fun calculate(temperature: Double, count: Int = 2) = calculator.evaluate(
        BotrytisRiskInput(weather(temperature, count), BotrytisHostTissue.FLOWERS))
    @Test fun documentedTemperatureEndpointsRemainEligible() {
        for (temperature in listOf(5.0, 30.0)) assertTrue(calculate(temperature).evaluationAvailable)
    }
    @Test fun colderWetHourIsUnavailableRatherThanExtrapolated() { assertFalse(calculate(4.99).evaluationAvailable) }
    @Test fun hotterWetHourIsUnavailableRatherThanExtrapolated() { assertFalse(calculate(30.01).evaluationAvailable) }
    @Test fun nonfiniteWetTemperaturesNeverBecomeNumericEstimates() {
        for (temperature in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            val result = calculate(temperature)
            assertFalse(result.evaluationAvailable)
            assertNull(result.predictedInfectionPercent)
        }
    }
    @Test fun oneUnsupportedHourCannotBeHiddenByAnInRangeMean() {
        val points = weather(20.0).mapIndexed { i, p -> if (i == 1) p.copy(temperatureCelsius = 35.0) else p }
        assertFalse(calculator.evaluate(BotrytisRiskInput(points, BotrytisHostTissue.FLOWERS)).evaluationAvailable)
    }
    @Test fun longestDocumentedWetExposureRemainsEligible() { assertTrue(calculate(20.0, 24).evaluationAvailable) }
    @Test fun longerWetExposureIsUnavailableRatherThanExtrapolated() { assertFalse(calculate(20.0, 25).evaluationAvailable) }
    @Test fun invalidDryTemperatureDoesNotCreateAWetEvent() {
        val points = weather(Double.NaN, 0)
        val result = calculator.evaluate(BotrytisRiskInput(points, BotrytisHostTissue.FLOWERS))
        assertTrue(result.evaluationAvailable)
        assertEquals(0.0, result.predictedInfectionPercent)
    }
    @Test fun modelReportsScopeFailureAsInsufficientWithNoPercentage() {
        val result = modelResult(weather(35.0)).result
        assertEquals(DiseaseRiskEvaluationStatus.INSUFFICIENT_DATA, result.evaluationStatus)
        assertNull(result.nativeRiskValue)
        assertEquals("NAIR_ALLEN_FLOWER_BERRY_V3_BOUNDED_INPUTS", result.modelVersion)
    }
    @Test fun statelessModelRejectsUnexpectedState() {
        val evaluation = modelResult(weather(20.0), object : DiseaseRiskModelState {})
        assertEquals(DiseaseRiskEvaluationStatus.MODEL_STATE_ERROR, evaluation.result.evaluationStatus)
        assertNull(evaluation.result.nativeRiskValue)
        assertNull(evaluation.nextState)
    }
    private fun modelResult(points: List<DiseaseRiskWeatherPoint>, state: DiseaseRiskModelState? = null) =
        BotrytisDiseaseRiskModel().evaluate(DiseaseRiskInput(1, 2, 3, "UTC", points, emptyList(),
            DiseaseRiskHostContext(PhenologicalStage.FLOWERING, null, emptyList())), state, 86_400_000L)
}

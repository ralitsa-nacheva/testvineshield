package com.rncoding.testvineshield.core.domain.disease_risk.powdery

import com.rncoding.testvineshield.core.domain.disease_risk.*
import kotlinx.datetime.LocalDate
import kotlin.time.Instant
import kotlin.test.*

class PowderyRevisedModelVerificationTest {
    private val date = LocalDate(2026, 6, 15)
    private val start = Instant.parse("2026-06-15T00:00:00Z").toEpochMilliseconds()
    private val model = PowderyMildewUcDavisDiseaseRiskModel()
    private fun input(temperatures: List<Double>) = DiseaseRiskInput(1, 2, 3, "UTC",
        temperatures.mapIndexed { i, t -> DiseaseRiskWeatherPoint(start + i * 3_600_000L, t,
            null, null, null, null, null, null, null) }, emptyList(), DiseaseRiskHostContext(null, null, emptyList()), date)
    private fun state() = PowderyMildewRiskState(true, 60, 0, LocalDate(2026, 6, 14))
    @Test fun invalidTemperaturePreservesEstablishedIndexAndCursor() {
        for (temperature in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            val previous = state()
            val result = model.evaluate(input(List(24) { if (it == 7) temperature else 25.0 }), previous, start + 86_400_000L)
            assertEquals(DiseaseRiskEvaluationStatus.INSUFFICIENT_DATA, result.result.evaluationStatus)
            assertEquals(previous, result.nextState)
            assertNull(result.result.nativeRiskValue)
        }
    }
    @Test fun invalidFirstWindowDoesNotCreateState() {
        val result = model.evaluate(input(List(24) { Double.NaN }), null, start + 86_400_000L)
        assertEquals(DiseaseRiskEvaluationStatus.INSUFFICIENT_DATA, result.result.evaluationStatus)
        assertNull(result.nextState)
    }
    @Test fun laterInvalidDayCannotPartiallyAdvanceTheBatchCursor() {
        val previous = state()
        val result = model.evaluate(input(List(48) { if (it == 30) Double.NaN else 25.0 }), previous, start + 172_800_000L)
        assertEquals(previous, result.nextState)
        assertEquals(DiseaseRiskEvaluationStatus.INSUFFICIENT_DATA, result.result.evaluationStatus)
    }
    @Test fun validV2StateContinuesWithoutResetOrMigration() {
        val result = model.evaluate(input(List(24) { 25.0 }), state(), start + 86_400_000L)
        assertEquals("UC_DAVIS_GUBLER_THOMAS_HOURLY_REVISED_V2", result.result.modelVersion)
        assertEquals(80.0, result.result.nativeRiskValue)
        assertEquals(date, (result.nextState as PowderyMildewRiskState).lastEvaluatedDate)
    }
    @Test fun conduciveBandRemainsInclusiveAndSixHoursConsecutive() {
        for ((temperature, expected) in listOf(21.0 to true, 30.0 to true, 20.99 to false, 30.01 to false)) {
            val result = PowderyMildewUcDavisCalculator().evaluateDay(
                PowderyMildewDailyTemperature(date, List(6) { temperature } + List(18) { 15.0 }), state())
            assertEquals(expected, result.dailyResult.qualifyingDay)
        }
        val separated = List(24) { if (it % 2 == 0) 25.0 else 15.0 }
        assertFalse(PowderyMildewUcDavisCalculator().evaluateDay(PowderyMildewDailyTemperature(date, separated), state()).dailyResult.qualifyingDay)
    }
    @Test fun revisedHeatThresholdRequiresTwoConsecutiveSamples() {
        for ((hot, expected) in listOf(listOf(38.0, 38.0) to true, listOf(38.0, 37.99) to false, listOf(38.0, 15.0, 38.0) to false)) {
            val values = List(6) { 25.0 } + hot
            val result = PowderyMildewUcDavisCalculator().evaluateDay(
                PowderyMildewDailyTemperature(date, values + List(24 - values.size) { 15.0 }), state())
            assertEquals(expected, result.dailyResult.highTemperaturePenalty)
            assertEquals(if (expected) 70 else 80, result.state.currentIndex)
        }
    }
    @Test fun sameDayReplayDoesNotIncreaseIndexTwice() {
        val first = model.evaluate(input(List(24) { 25.0 }), state(), start + 86_400_000L)
        val again = model.evaluate(input(List(24) { 25.0 }), first.nextState, start + 86_400_000L)
        assertEquals(first.nextState, again.nextState)
        assertEquals(80, (again.nextState as PowderyMildewRiskState).currentIndex)
    }
    @Test fun missingCalendarDayDoesNotAdvanceState() {
        val hours = List(24) { 25.0 } + List(24) { 15.0 } + List(24) { 25.0 }
        val full = input(hours)
        val result = model.evaluate(full.copy(hourlyWeather = full.hourlyWeather.filterIndexed { i, _ -> i !in 24..47 }), state(), start + 259_200_000L)
        assertEquals(DiseaseRiskEvaluationStatus.INSUFFICIENT_DATA, result.result.evaluationStatus)
        assertEquals(state(), result.nextState)
    }
}

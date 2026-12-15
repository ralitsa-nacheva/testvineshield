package com.rncoding.testvineshield.core.domain.disease_risk.downy

import com.rncoding.testvineshield.core.domain.disease_risk.*
import kotlin.test.*

/** Synthetic hourly fixtures; no field observations or infection diagnosis. */
class DownyMildewSecondarySequenceTest {
    private val calculator = DownyMildewSecondaryInfectionCalculator()
    private fun point(hour: Int, temperature: Double = 15.0, wet: Boolean? = true,
        night: Boolean = hour < 4, humidity: Double? = 99.0) = DiseaseRiskWeatherPoint(
        hour * 3_600_000L, temperature, humidity, null, null, null, null,
        EnvironmentalMeasurement(wet, MeasurementSource.WEATHER_MODEL, MeasurementConfidence.MODERATE), !night)
    private fun evaluate(hours: List<DiseaseRiskWeatherPoint>) = calculator.evaluate(
        DownyMildewSecondaryInput(hours, activeOilSpotsObserved = true))
    private fun firstNight() = List(4) { point(it) }

    @Test fun separatedQualifyingWetSpellCannotProveInfection() {
        val result = evaluate(firstNight() + point(4, wet = false) + (5..7).map { point(it) })
        assertTrue(result.sporulationConditionsMet)
        assertEquals(3 * 3_600_000L, result.sporulationCompletedAt)
        assertNull(result.maximumWetDegreeHours)
        assertNull(result.wetnessThresholdMet)
        assertNull(result.infectionConditionsMet)
    }
    @Test fun laterWetSpellCannotExtendAShortLinkedSpell() {
        val result = evaluate(firstNight() + point(4, 30.0) + point(5, wet = false) +
            (6..8).map { point(it) })
        assertEquals(30.0, result.maximumWetDegreeHours)
        assertNull(result.infectionConditionsMet)
    }
    @Test fun newSporulationAfterDryingCanEstablishANewLink() {
        val result = evaluate(firstNight() + point(4, wet = false) +
            (5..8).map { point(it, night = true) } + (9..11).map { point(it) })
        assertEquals(true, result.infectionConditionsMet)
        assertEquals(45.0, result.maximumWetDegreeHours)
        // Existing diagnostic reports the earliest completion, not the infection's time.
        assertEquals(3 * 3_600_000L, result.sporulationCompletedAt)
    }
    @Test fun wetnessBeforeLaterCompletionIsNotCounted() {
        val result = evaluate(firstNight() + point(4, wet = false) +
            (5..8).map { point(it, 30.0, night = true) } + point(9, 15.0))
        assertEquals(15.0, result.maximumWetDegreeHours)
        assertNull(result.infectionConditionsMet)
    }
    @Test fun completionInsideExistingWetSpellUsesOnlyFollowingHours() {
        val result = evaluate(firstNight() + point(4, wet = false) + point(5) +
            (6..9).map { point(it, night = true) } + (10..12).map { point(it) })
        assertEquals(45.0, result.maximumWetDegreeHours)
        assertEquals(true, result.infectionConditionsMet)
    }
    @Test fun ongoingQualifyingNightDoesNotDoubleCountWetHours() {
        val result = evaluate((0..6).map { point(it, night = true) })
        assertEquals(45.0, result.maximumWetDegreeHours)
        assertEquals(true, result.infectionConditionsMet)
    }
    @Test fun earlierProvenSequenceRemainsProvenAfterLaterDrying() {
        val result = evaluate(firstNight() + (4..6).map { point(it) } + point(7, wet = false) + point(8))
        assertEquals(true, result.infectionConditionsMet)
        assertEquals(45.0, result.maximumWetDegreeHours)
    }
    @Test fun separatedSubthresholdSpellsAreNotAddedTogether() {
        val result = evaluate(firstNight() + point(4, 30.0) + point(5, wet = false) + point(6, 30.0))
        assertEquals(30.0, result.maximumWetDegreeHours)
        assertEquals(false, result.infectionConditionsMet)
    }
    @Test fun dryPostWindowRemainsKnownNegative() {
        assertEquals(false, evaluate(firstNight() + point(4, wet = false)).infectionConditionsMet)
    }
    @Test fun unknownWetnessDoesNotBecomeADryBridge() {
        val result = evaluate(firstNight() + point(4, wet = null) + (5..7).map { point(it) })
        assertNull(result.infectionConditionsMet)
    }
    @Test fun missingHumidityCannotEstablishTheLaterLink() {
        val result = evaluate(firstNight() + point(4, wet = false) +
            (5..8).map { point(it, night = true, humidity = if (it == 6) null else 99.0) } +
            (9..11).map { point(it) })
        assertNull(result.infectionConditionsMet)
        assertNull(result.maximumWetDegreeHours)
    }
    @Test fun missingTimestampCannotBridgePeriods() {
        assertNull(evaluate(firstNight() + (5..7).map { point(it) }).infectionConditionsMet)
    }
    @Test fun exactSourceExampleThreeHoursAtFifteenMeetsFortyFive() {
        val result = evaluate(firstNight() + (4..6).map { point(it) })
        assertEquals(45.0, result.maximumWetDegreeHours)
        assertEquals(true, result.infectionConditionsMet)
    }
    @Test fun belowThresholdLinkedSpellRemainsNegative() {
        assertEquals(false, evaluate(firstNight() + point(4) + point(5) + point(6, 14.99)).infectionConditionsMet)
    }
    @Test fun missingFollowingHoursRemainUnknown() {
        assertNull(evaluate(firstNight()).infectionConditionsMet)
    }
    @Test fun fullHourlyWindowCanContainTheLinkedSequence() {
        val hours = List(24) { point(it, wet = it in 4..6) }
        assertEquals(true, evaluate(hours).infectionConditionsMet)
    }
    @Test fun identicalReplayAndReorderedInputProduceIdenticalResults() {
        val hours = firstNight() + (4..6).map { point(it) }
        assertEquals(evaluate(hours), evaluate(hours))
        assertEquals(evaluate(hours), evaluate(hours.reversed()))
    }
    @Test fun noSporulationStateLeaksAcrossCallsOrSeasons() {
        val hours = firstNight() + (4..6).map { point(it) }
        assertEquals(true, evaluate(hours).infectionConditionsMet)
        val later = List(7) { point(it, night = false).copy(timestamp = (it + 10000L) * 3_600_000L) }
        assertEquals(false, evaluate(later).infectionConditionsMet)
        assertEquals(true, evaluate(hours).infectionConditionsMet)
    }
}

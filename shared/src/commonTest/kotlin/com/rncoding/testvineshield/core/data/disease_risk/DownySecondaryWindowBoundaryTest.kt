package com.rncoding.testvineshield.core.data.disease_risk

import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.disease_risk.downy.DownyMildewPrimaryState
import kotlinx.datetime.LocalDate
import kotlin.time.Instant
import kotlin.test.*

class DownySecondaryWindowBoundaryTest {
    private val policy = DefaultDiseaseRiskWeatherWindowPolicy()
    private val hour = 3_600_000L
    private fun window(now: String, zone: String = "UTC", start: LocalDate? = LocalDate(2026, 6, 15)) =
        policy.getWindow(DiseaseRiskModelType.DOWNY_MILDEW_SECONDARY,
            Instant.parse(now).toEpochMilliseconds(), zone, start, null)
    private fun assertEmpty(window: DiseaseRiskWeatherWindow) =
        assertEquals(window.endTimestamp, window.startTimestamp)

    @Test fun futureMonitoringDateDoesNotEvaluateEarlierWeather() {
        assertEmpty(window("2026-06-14T12:30:00Z"))
    }
    @Test fun firstPartialWindowDoesNotBecomeCalculatedNegative() {
        assertEmpty(window("2026-06-15T23:59:59Z"))
    }
    @Test fun firstCompleteTwentyFourHoursIsEligibleAtExclusiveEnd() {
        val result = window("2026-06-16T00:00:00Z")
        assertEquals(Instant.parse("2026-06-15T00:00:00Z").toEpochMilliseconds(), result.startTimestamp)
        assertEquals(24 * hour, result.endTimestamp - result.startTimestamp)
    }
    @Test fun currentIncompleteHourRemainsExcluded() {
        val result = window("2026-06-16T12:37:00Z")
        assertEquals(Instant.parse("2026-06-16T12:00:00Z").toEpochMilliseconds(), result.endTimestamp)
        assertEquals(24 * hour, result.endTimestamp - result.startTimestamp)
    }
    @Test fun boundaryIsVineyardLocalInHalfHourZone() {
        assertEmpty(window("2026-06-15T17:59:00Z", "Asia/Kolkata"))
        val result = window("2026-06-15T18:30:00Z", "Asia/Kolkata")
        assertEquals(Instant.parse("2026-06-14T18:30:00Z").toEpochMilliseconds(), result.startTimestamp)
        assertEquals(24 * hour, result.endTimestamp - result.startTimestamp)
    }
    @Test fun springClockChangeStillRequiresTwentyFourElapsedHours() {
        val start = LocalDate(2026, 3, 29)
        assertEmpty(window("2026-03-29T21:00:00Z", "Europe/Sofia", start))
        val result = window("2026-03-29T22:00:00Z", "Europe/Sofia", start)
        assertEquals(Instant.parse("2026-03-28T22:00:00Z").toEpochMilliseconds(), result.startTimestamp)
    }
    @Test fun autumnClockChangeUsesElapsedHoursRatherThanAWholeCalendarDay() {
        val result = window("2026-10-25T21:00:00Z", "Europe/Sofia", LocalDate(2026, 10, 25))
        assertEquals(Instant.parse("2026-10-24T21:00:00Z").toEpochMilliseconds(), result.startTimestamp)
        assertEquals(24 * hour, result.endTimestamp - result.startTimestamp)
    }
    @Test fun absentDateKeepsExistingDirectCallCompatibility() {
        assertEquals(24 * hour, window("2026-06-15T12:00:00Z", start = null).let { it.endTimestamp - it.startTimestamp })
    }
    @Test fun incompatibleStateStillFailsRatherThanResetting() {
        assertFailsWith<IllegalArgumentException> {
            policy.getWindow(DiseaseRiskModelType.DOWNY_MILDEW_SECONDARY,
                Instant.parse("2026-06-16T12:00:00Z").toEpochMilliseconds(), "UTC", null, DownyMildewPrimaryState())
        }
    }
    @Test fun otherStatelessModelPolicyIsUnchanged() {
        val result = policy.getWindow(DiseaseRiskModelType.POWDERY_MILDEW_ASCOSPORE,
            Instant.parse("2026-06-15T12:00:00Z").toEpochMilliseconds(), "UTC", LocalDate(2026, 6, 16), null)
        assertEquals(24 * hour, result.endTimestamp - result.startTimestamp)
    }
}

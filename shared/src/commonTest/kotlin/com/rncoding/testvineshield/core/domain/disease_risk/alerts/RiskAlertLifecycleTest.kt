package com.rncoding.testvineshield.core.domain.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.*
import kotlin.test.*

class RiskAlertLifecycleTest {
    @Test fun delayedSameWindowCorrectionCannotSupersedeANewerCommittedAssessment() {
        val first = active()
        val corrected = apply(first, evidence(digest = "c".repeat(64))).state
        val stale = RiskAlertLifecycle.apply(corrected, assess(evidence()), first.latest.canonicalKey)
        assertEquals(RiskAlertTransitionKind.STALE_SNAPSHOT, stale.kind)
        assertSame(corrected, stale.state)
    }
    @Test fun concurrentFirstWriterCannotCreateASecondEpisodeFromAnEmptySnapshot() {
        val committed = active()
        val stale = RiskAlertLifecycle.apply(committed, assess(evidence(25)), null)
        assertEquals(RiskAlertTransitionKind.STALE_SNAPSHOT, stale.kind)
        assertSame(committed, stale.state)
    }

    @Test fun coverageChangeRejectsStaleReviewEvenIfEpisodeRevisionIsUnchanged() {
        val old = active(); val episode = checkNotNull(old.episode)
        val uncertain = apply(old, evidence(25, status = DiseaseRiskEvaluationStatus.INSUFFICIENT_DATA)).state
        assertSame(uncertain, RiskAlertLifecycle.review(uncertain, episode.key, episode.revision, 123,
            old.latest.canonicalKey).state)
    }

    @Test fun callerCannotForgeNegativeFromHighRiskToClearAnAlert() {
        assertFailsWith<IllegalArgumentException> {
            RiskAlertLifecycle.apply(active(), RiskAlertAssessment.Negative(evidence(25)), active().latest.canonicalKey)
        }
    }
    @Test fun callerCannotForgePositiveFromUnqualifiedModel() {
        assertFailsWith<IllegalArgumentException> {
            RiskAlertLifecycle.apply(null, RiskAlertAssessment.Positive(evidence(scope = alertScope(type = DiseaseRiskModelType.BOTRYTIS)),
                com.rncoding.testvineshield.core.domain.datamodels.enums.AlertSeverity.HIGH), null)
        }
    }
    @Test fun nonoverlappingSupportStartsNewReviewedSeparatelyEpisode() {
        val change = apply(active(), evidence(49))
        assertEquals(RiskAlertTransitionKind.REPLACED, change.kind)
        assertEquals(RiskAlertInvalidationReason.COVERAGE_GAP, change.archivedEpisode?.invalidationReason)
        assertEquals(2, change.state.episodeCount)
        assertNull(change.state.episode?.reviewedAt)
    }
    @Test fun adjacentCompleteWindowsCanContinueTheSameEpisode() {
        val old = active()
        assertEquals(old.episode?.key, apply(old, evidence(48)).state.episode?.key)
    }
    @Test fun configurationInvalidationDoesNotRewriteResolvedHistory() {
        val closed = apply(active(), evidence(25, level = DiseaseRiskLevel.NONE, event = null)).state
        assertSame(closed, RiskAlertLifecycle.invalidate(closed, RiskAlertInvalidationReason.CONFIGURATION_CHANGED).state)
    }
    @Test fun alertCounterExhaustionFailsClosed() {
        val closed = apply(active(), evidence(25, level = DiseaseRiskLevel.NONE, event = null)).state.copy(episodeCount = Long.MAX_VALUE)
        assertFailsWith<IllegalArgumentException> { apply(closed, evidence(26)) }
    }
    private fun apply(previous: RiskAlertSeriesState?, item: RiskAlertEvidence) = RiskAlertLifecycle.apply(previous, assess(item), previous?.latest?.canonicalKey)
    @Test fun firstPositiveCreatesAnActiveUnreviewedEpisode() {
        val change = apply(null, evidence())
        assertEquals(RiskAlertTransitionKind.CREATED, change.kind)
        assertEquals(1, change.state.episodeCount)
        assertEquals(GeneratedRiskAlertStatus.ACTIVE, change.state.episode?.status)
        assertNull(change.state.episode?.reviewedAt)
    }
    @Test fun retryDoesNotChangeRevisionOrReview() {
        val state = active()
        val change = apply(state, evidence(calculatedAt = 999_999_999))
        assertEquals(RiskAlertTransitionKind.UNCHANGED, change.kind)
        assertSame(state, change.state)
    }
    @Test fun overlappingWindowUpdatesOneOngoingEpisode() {
        val old = active()
        val change = apply(old, evidence(25))
        assertEquals(RiskAlertTransitionKind.UPDATED, change.kind)
        assertEquals(old.episode?.key, change.state.episode?.key)
        assertEquals(1, change.state.episodeCount)
        assertEquals(25 * 3_600_000L, change.state.episode?.supportingEvidence?.window?.endExclusive)
    }
    @Test fun reviewDoesNotResolveOrInvalidateConditions() {
        val old = active(); val episode = checkNotNull(old.episode)
        val changed = RiskAlertLifecycle.review(old, episode.key, episode.revision, 123, old.latest.canonicalKey)
        assertEquals(RiskAlertTransitionKind.REVIEWED, changed.kind)
        assertEquals(GeneratedRiskAlertStatus.ACTIVE, changed.state.episode?.status)
        assertEquals(123, changed.state.episode?.reviewedAt)
    }
    @Test fun continuedSameSeverityPreservesReview() {
        val old = active(); val episode = checkNotNull(old.episode)
        val reviewed = RiskAlertLifecycle.review(old, episode.key, episode.revision, 123, old.latest.canonicalKey).state
        assertEquals(123, apply(reviewed, evidence(25)).state.episode?.reviewedAt)
    }
    @Test fun escalationRequiresFreshReview() {
        val old = apply(null, evidence(level = DiseaseRiskLevel.MODERATE)).state
        val episode = checkNotNull(old.episode)
        val reviewed = RiskAlertLifecycle.review(old, episode.key, episode.revision, 123, old.latest.canonicalKey).state
        assertNull(apply(reviewed, evidence(25)).state.episode?.reviewedAt)
    }
    @Test fun newerNegativeResolvesConditionsWithoutDeclaringDiseaseCured() {
        val change = apply(active(), evidence(25, level = DiseaseRiskLevel.NONE, event = null))
        assertEquals(RiskAlertTransitionKind.RESOLVED, change.kind)
        assertEquals(GeneratedRiskAlertStatus.RESOLVED, change.state.episode?.status)
        assertNotNull(change.state.episode?.closedBy)
    }
    @Test fun unknownNewerWindowRetainsEpisodeAndMarksCoverageUncertain() {
        val old = active()
        val change = apply(old, evidence(25, status = DiseaseRiskEvaluationStatus.INSUFFICIENT_DATA))
        assertEquals(old.episode, change.state.episode)
        assertTrue(change.state.coverageUncertain)
    }
    @Test fun negativeBeforeAnyPositiveStillPersistsCursor() {
        val negative = apply(null, evidence(25, level = DiseaseRiskLevel.NONE, event = null)).state
        assertNull(negative.episode)
        assertEquals(0, negative.episodeCount)
        assertEquals(RiskAlertTransitionKind.UNCHANGED, apply(negative, evidence()).kind)
    }
    @Test fun delayedPositiveCannotReopenAfterNewerNegative() {
        val closed = apply(active(), evidence(26, level = DiseaseRiskLevel.NONE, event = null)).state
        val change = apply(closed, evidence(25))
        assertSame(closed, change.state)
        assertEquals(GeneratedRiskAlertStatus.RESOLVED, change.state.episode?.status)
    }
    @Test fun delayedNegativeCannotResolveNewerPositive() {
        val newer = apply(active(), evidence(26)).state
        assertSame(newer, apply(newer, evidence(25, level = DiseaseRiskLevel.NONE, event = null)).state)
    }
    @Test fun unknownWindowAlsoPreventsOlderBackfillFromReopening() {
        val empty = apply(null, evidence(26, status = DiseaseRiskEvaluationStatus.INSUFFICIENT_DATA)).state
        assertSame(empty, apply(empty, evidence(25)).state)
    }
    @Test fun laterRecurrenceCreatesNewEpisodeAndPreservesClosedHistory() {
        val closed = apply(active(), evidence(25, level = DiseaseRiskLevel.NONE, event = null)).state
        val change = apply(closed, evidence(26))
        assertEquals(2, change.state.episodeCount)
        assertEquals(closed.episode, change.archivedEpisode)
        assertNotEquals(closed.episode?.key, change.state.episode?.key)
    }
    @Test fun correctedSameWindowInvalidatesRatherThanResolvesOldClaim() {
        val change = apply(active(), evidence(level = DiseaseRiskLevel.NONE, event = null, digest = "c".repeat(64)))
        assertEquals(RiskAlertTransitionKind.INVALIDATED, change.kind)
        assertEquals(RiskAlertInvalidationReason.EVIDENCE_REVISED, change.state.episode?.invalidationReason)
    }
    @Test fun correctedPositiveArchivesInvalidatedClaimAndCreatesNewEpisode() {
        val change = apply(active(), evidence(digest = "c".repeat(64)))
        assertEquals(RiskAlertTransitionKind.REPLACED, change.kind)
        assertEquals(GeneratedRiskAlertStatus.INVALIDATED, change.archivedEpisode?.status)
        assertEquals(2, change.state.episodeCount)
        assertEquals(GeneratedRiskAlertStatus.ACTIVE, change.state.episode?.status)
    }
    @Test fun scopeAndTenantChangesCannotRetargetOldAlert() {
        assertFailsWith<IllegalArgumentException> { apply(active(), evidence(25, scope = alertScope(owner = 7))) }
        assertFailsWith<IllegalArgumentException> { apply(active(), evidence(25, scope = alertScope().copy(weatherGeneration = "new"))) }
    }
    @Test fun staleReviewRevisionDoesNotOverwriteNewEvidence() {
        val old = active(); val episode = checkNotNull(old.episode)
        val newer = apply(old, evidence(25)).state
        assertSame(newer, RiskAlertLifecycle.review(newer, episode.key, episode.revision, 123, newer.latest.canonicalKey).state)
    }
    @Test fun priorEpisodeReviewCannotApplyToNewEpisodeWithSameRevision() {
        val old = active(); val episode = checkNotNull(old.episode)
        val closed = apply(old, evidence(25, level = DiseaseRiskLevel.NONE, event = null)).state
        val newer = apply(closed, evidence(26)).state
        assertSame(newer, RiskAlertLifecycle.review(newer, episode.key, 1, 123, newer.latest.canonicalKey).state)
    }
    @Test fun explicitInvalidationIsIdempotentAndCannotBeReviewedAway() {
        val invalid = RiskAlertLifecycle.invalidate(active(), RiskAlertInvalidationReason.CONFIGURATION_CHANGED).state
        assertEquals(RiskAlertTransitionKind.UNCHANGED, RiskAlertLifecycle.invalidate(invalid, RiskAlertInvalidationReason.CONFIGURATION_CHANGED).kind)
        val episode = checkNotNull(invalid.episode)
        assertEquals(RiskAlertTransitionKind.UNCHANGED, RiskAlertLifecycle.review(invalid, episode.key, episode.revision, 123, invalid.latest.canonicalKey).kind)
        assertEquals(RiskAlertTransitionKind.UNCHANGED, apply(invalid, evidence()).kind)
    }
    @Test fun duplicateUnknownDoesNotIncreaseRevisionOrChangeCursor() {
        val item = evidence(status = DiseaseRiskEvaluationStatus.INSUFFICIENT_DATA)
        val old = apply(null, item).state
        assertSame(old, apply(old, item).state)
    }
}

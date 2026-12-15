package com.rncoding.testvineshield.core.domain.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.datamodels.enums.AlertSeverity

enum class GeneratedRiskAlertStatus { ACTIVE, RESOLVED, INVALIDATED }
enum class RiskAlertInvalidationReason { EVIDENCE_REVISED, COVERAGE_GAP, CONFIGURATION_CHANGED, WEATHER_REPLACED, MODEL_CHANGED, SCOPE_REMOVED }

@ConsistentCopyVisibility
data class GeneratedRiskAlert internal constructor(
    val number: Long,
    val firstEvidence: RiskAlertEvidence,
    val supportingEvidence: RiskAlertEvidence,
    val severity: AlertSeverity,
    val status: GeneratedRiskAlertStatus,
    val revision: Long,
    val reviewedAt: Long? = null,
    val closedBy: RiskAlertEvidence? = null,
    val invalidationReason: RiskAlertInvalidationReason? = null
) {
    val key: String get() = canonicalFields(listOf("risk-alert-episode-v1", firstEvidence.scope.canonicalKey, number.toString()))
}

/** Persist this stream cursor even when episode is null: late positives must not override newer negatives. */
@ConsistentCopyVisibility
data class RiskAlertSeriesState internal constructor(
    val latest: RiskAlertAssessment,
    val episodeCount: Long,
    val episode: GeneratedRiskAlert?
) {
    val scope: RiskAlertScope get() = latest.evidence.scope
    val coverageUncertain: Boolean get() = latest is RiskAlertAssessment.Unavailable
}

enum class RiskAlertTransitionKind { UNCHANGED, STALE_SNAPSHOT, CURSOR_ONLY, CREATED, UPDATED, RESOLVED, INVALIDATED, REPLACED, REVIEWED }
data class RiskAlertTransition(
    val state: RiskAlertSeriesState,
    val kind: RiskAlertTransitionKind,
    val archivedEpisode: GeneratedRiskAlert? = null
)

/** Pure lifecycle decisions. Storage must apply cursor, episode, evidence and audit changes atomically with CAS. */
object RiskAlertLifecycle {
    fun apply(previous: RiskAlertSeriesState?, assessment: RiskAlertAssessment,
        expectedPreviousAssessmentKey: String?): RiskAlertTransition {
        if (previous != null) require(previous.scope == assessment.evidence.scope) { "Cannot retarget an alert stream" }
        if (previous?.latest?.canonicalKey != expectedPreviousAssessmentKey) {
            require(previous != null) { "Expected alert stream no longer exists" }
            return RiskAlertTransition(previous, RiskAlertTransitionKind.STALE_SNAPSHOT)
        }
        // Positive/negative commands are not an escape hatch around the policy.
        if (assessment !is RiskAlertAssessment.Unavailable) {
            val approved = RiskAlertPolicy.assess(assessment.evidence, monitoringEnabled = true, automaticAlertsEnabled = true)
            require((assessment is RiskAlertAssessment.Positive && approved is RiskAlertAssessment.Positive &&
                assessment.severity == approved.severity) ||
                (assessment is RiskAlertAssessment.Negative && approved is RiskAlertAssessment.Negative)) {
                "Assessment does not match the reviewed alert policy"
            }
        }
        if (previous != null) {
            require(previous.scope == assessment.evidence.scope) { "Cannot retarget an alert stream" }
            val old = previous.latest.evidence
            val new = assessment.evidence
            if (new.window.endExclusive < old.window.endExclusive ||
                (new.canonicalKey == old.canonicalKey && sameAssessment(previous.latest, assessment)))
                return RiskAlertTransition(previous, RiskAlertTransitionKind.UNCHANGED)
            // Different inputs/results or eligibility for the same window revise the earlier claim.
            if (new.window.endExclusive == old.window.endExclusive && previous.episode?.status == GeneratedRiskAlertStatus.ACTIVE) {
                val invalid = previous.episode.copy(status = GeneratedRiskAlertStatus.INVALIDATED,
                    revision = next(previous.episode.revision), closedBy = new,
                    invalidationReason = RiskAlertInvalidationReason.EVIDENCE_REVISED)
                if (assessment is RiskAlertAssessment.Positive) {
                    val created = create(next(previous.episodeCount), assessment)
                    return RiskAlertTransition(RiskAlertSeriesState(assessment, created.number, created),
                        RiskAlertTransitionKind.REPLACED, invalid)
                }
                return RiskAlertTransition(RiskAlertSeriesState(assessment, previous.episodeCount, invalid),
                    RiskAlertTransitionKind.INVALIDATED)
            }
        }
        val oldEpisode = previous?.episode
        val count = previous?.episodeCount ?: 0
        return when (assessment) {
            is RiskAlertAssessment.Positive -> {
                if (oldEpisode?.status == GeneratedRiskAlertStatus.ACTIVE) {
                    if (assessment.evidence.window.startInclusive > oldEpisode.supportingEvidence.window.endExclusive) {
                        val invalid = oldEpisode.copy(status = GeneratedRiskAlertStatus.INVALIDATED,
                            revision = next(oldEpisode.revision), closedBy = assessment.evidence,
                            invalidationReason = RiskAlertInvalidationReason.COVERAGE_GAP)
                        val created = create(next(count), assessment)
                        return RiskAlertTransition(RiskAlertSeriesState(assessment, created.number, created),
                            RiskAlertTransitionKind.REPLACED, invalid)
                    }
                    val escalated = assessment.severity == AlertSeverity.HIGH && oldEpisode.severity != AlertSeverity.HIGH
                    val updated = oldEpisode.copy(supportingEvidence = assessment.evidence,
                        severity = assessment.severity, revision = next(oldEpisode.revision),
                        reviewedAt = if (escalated) null else oldEpisode.reviewedAt)
                    RiskAlertTransition(RiskAlertSeriesState(assessment, count, updated), RiskAlertTransitionKind.UPDATED)
                } else {
                    val created = create(next(count), assessment)
                    RiskAlertTransition(RiskAlertSeriesState(assessment, created.number, created),
                        RiskAlertTransitionKind.CREATED, oldEpisode)
                }
            }
            is RiskAlertAssessment.Negative -> {
                val closed = if (oldEpisode?.status == GeneratedRiskAlertStatus.ACTIVE)
                    oldEpisode.copy(status = GeneratedRiskAlertStatus.RESOLVED, closedBy = assessment.evidence,
                        revision = next(oldEpisode.revision)) else oldEpisode
                RiskAlertTransition(RiskAlertSeriesState(assessment, count, closed),
                    if (closed != oldEpisode) RiskAlertTransitionKind.RESOLVED else RiskAlertTransitionKind.CURSOR_ONLY)
            }
            is RiskAlertAssessment.Unavailable -> RiskAlertTransition(
                RiskAlertSeriesState(assessment, count, oldEpisode), RiskAlertTransitionKind.CURSOR_ONLY)
        }
    }

    fun review(previous: RiskAlertSeriesState, expectedEpisodeKey: String, expectedRevision: Long,
        reviewedAt: Long, expectedAssessmentKey: String): RiskAlertTransition {
        require(reviewedAt >= 0)
        val episode = previous.episode
        if (previous.latest.canonicalKey != expectedAssessmentKey ||
            episode == null || episode.key != expectedEpisodeKey || episode.revision != expectedRevision ||
            episode.status == GeneratedRiskAlertStatus.INVALIDATED || episode.reviewedAt != null)
            return RiskAlertTransition(previous, RiskAlertTransitionKind.UNCHANGED)
        return RiskAlertTransition(previous.copy(episode = episode.copy(reviewedAt = reviewedAt,
            revision = next(episode.revision))), RiskAlertTransitionKind.REVIEWED)
    }

    /** Called only after storage verifies the configuration/source/ownership mutation in its transaction. */
    fun invalidate(previous: RiskAlertSeriesState, reason: RiskAlertInvalidationReason): RiskAlertTransition {
        val episode = previous.episode
        if (episode == null || episode.status != GeneratedRiskAlertStatus.ACTIVE)
            return RiskAlertTransition(previous, RiskAlertTransitionKind.UNCHANGED)
        return RiskAlertTransition(previous.copy(episode = episode.copy(status = GeneratedRiskAlertStatus.INVALIDATED,
            revision = next(episode.revision), invalidationReason = reason)), RiskAlertTransitionKind.INVALIDATED)
    }

    private fun create(number: Long, assessment: RiskAlertAssessment.Positive) = GeneratedRiskAlert(number,
        assessment.evidence, assessment.evidence, assessment.severity, GeneratedRiskAlertStatus.ACTIVE, 1)
    private fun next(value: Long): Long {
        require(value < Long.MAX_VALUE) { "Alert counter exhausted" }
        return value + 1
    }
    private fun sameAssessment(a: RiskAlertAssessment, b: RiskAlertAssessment): Boolean = when {
        a is RiskAlertAssessment.Positive && b is RiskAlertAssessment.Positive -> a.severity == b.severity
        a is RiskAlertAssessment.Negative && b is RiskAlertAssessment.Negative -> true
        a is RiskAlertAssessment.Unavailable && b is RiskAlertAssessment.Unavailable -> a.reason == b.reason
        else -> false
    }
}

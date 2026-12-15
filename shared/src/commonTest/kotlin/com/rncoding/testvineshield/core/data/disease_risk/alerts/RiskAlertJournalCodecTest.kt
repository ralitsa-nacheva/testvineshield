package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.*
import kotlin.test.*

class RiskAlertJournalCodecTest {
    @Test fun archivedEpisodeIsIndependentlyReadable() {
        val old=active()
        val archived=checkNotNull(RiskAlertLifecycle.apply(old,assess(evidence(digest="c".repeat(64))),old.latest.canonicalKey).archivedEpisode)
        val text=RiskAlertJournalCodec.encodeEpisode(archived)
        val decoded=RiskAlertJournalCodec.decodeEpisode(text)
        assertEquals(archived.key,decoded.key)
        assertEquals(GeneratedRiskAlertStatus.INVALIDATED,decoded.status)
        assertEquals(text,RiskAlertJournalCodec.encodeEpisode(decoded))
    }

    private fun roundTrip(state: RiskAlertSeriesState) {
        val text = RiskAlertJournalCodec.encodeState(state)
        val decoded = RiskAlertJournalCodec.decodeState(text)
        assertEquals(text, RiskAlertJournalCodec.encodeState(decoded))
        assertEquals(state.latest.canonicalKey, decoded.latest.canonicalKey)
        assertEquals(state.episode?.key, decoded.episode?.key)
        assertEquals(state.episode?.reviewedAt, decoded.episode?.reviewedAt)
    }
    @Test fun activeAndReviewedStatesRoundTrip() {
        val old = active(); roundTrip(old)
        val e = checkNotNull(old.episode)
        roundTrip(RiskAlertLifecycle.review(old,e.key,e.revision,123,old.latest.canonicalKey).state)
    }
    @Test fun negativeAndUnavailableCursorOnlyStatesRoundTrip() {
        roundTrip(RiskAlertLifecycle.apply(null,assess(evidence(level=DiseaseRiskLevel.NONE,event=null)),null).state)
        roundTrip(RiskAlertLifecycle.apply(null,assess(evidence(status=DiseaseRiskEvaluationStatus.INSUFFICIENT_DATA)),null).state)
    }
    @Test fun closedInvalidatedAndRecurrentStatesRoundTrip() {
        val old=active()
        roundTrip(RiskAlertLifecycle.apply(old,assess(evidence(25,level=DiseaseRiskLevel.NONE,event=null)),old.latest.canonicalKey).state)
        roundTrip(RiskAlertLifecycle.invalidate(old,RiskAlertInvalidationReason.CONFIGURATION_CHANGED).state)
        roundTrip(RiskAlertLifecycle.apply(old,assess(evidence(digest="c".repeat(64))),old.latest.canonicalKey).state)
    }
    @Test fun unicodeNullAndExtremeFiniteFactorsRoundTrip() {
        val item=evidence(factors=listOf(DiseaseRiskFactor("Температура",Double.MAX_VALUE,"°C",null),DiseaseRiskFactor("wet",null,null,false)))
        roundTrip(RiskAlertLifecycle.apply(null,assess(item),null).state)
    }
    @Test fun duplicateUnknownAndQuotedNumberPayloadsAreRejected() {
        val text=RiskAlertJournalCodec.encodeState(active())
        for (invalid in listOf(text.replace("\"version\":1","\"version\":1,\"version\":1"),
            text.replace("\"version\":1","\"version\":\"1\""),text.dropLast(1)+",\"extra\":0}"))
            assertFails { RiskAlertJournalCodec.decodeState(invalid) }
    }
    @Test fun oversizedAndDeepPayloadsAreRejected() {
        assertFails { RiskAlertJournalCodec.decodeState(" ".repeat(524289)) }
        assertFails { RiskAlertJournalCodec.decodeState("[".repeat(20)+"]".repeat(20)) }
    }
    @Test fun malformedCountersAndScopeCopiesAreRejected() {
        val text=RiskAlertJournalCodec.encodeState(active())
        assertFails { RiskAlertJournalCodec.decodeState(text.replace("\"count\":1","\"count\":-1")) }
        assertFails { RiskAlertJournalCodec.decodeState(text.replaceFirst("generation-1","generation-other")) }
    }
    @Test fun receiptCanonicalKeySurvivesEncoding() {
        val item=assess(evidence())
        assertEquals(item.canonicalKey,RiskAlertJournalCodec.decodeAssessment(RiskAlertJournalCodec.encodeAssessment(item)).canonicalKey)
    }
}

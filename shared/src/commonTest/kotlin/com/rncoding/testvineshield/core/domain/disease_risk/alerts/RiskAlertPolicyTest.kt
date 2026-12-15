package com.rncoding.testvineshield.core.domain.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.AlertSeverity
import kotlin.test.*

class RiskAlertPolicyTest {
    private fun reason(assessment: RiskAlertAssessment) = assertIs<RiskAlertAssessment.Unavailable>(assessment).reason
    @Test fun automaticGenerationRequiresExplicitOptIn() {
        assertEquals(RiskAlertHoldReason.AUTOMATION_NOT_ENABLED, reason(RiskAlertPolicy.assess(evidence(), true)))
    }
    @Test fun disabledMonitoringDoesNotProducePositiveOrNegative() {
        assertEquals(RiskAlertHoldReason.MONITORING_DISABLED, reason(RiskAlertPolicy.assess(evidence(), false, true)))
    }
    @Test fun incompleteAndUnsupportedStatusesRemainUnavailable() {
        for (status in DiseaseRiskEvaluationStatus.entries.filter { it != DiseaseRiskEvaluationStatus.CALCULATED })
            assertEquals(RiskAlertHoldReason.INCOMPLETE_OR_UNSUPPORTED_EVALUATION, reason(assess(evidence(status = status))))
    }
    @Test fun lowConfidenceCannotCreateOrClearAnAlert() {
        for (risk in listOf(DiseaseRiskLevel.NONE, DiseaseRiskLevel.HIGH))
            assertEquals(RiskAlertHoldReason.LOW_CONFIDENCE, reason(assess(evidence(level = risk, confidence = DiseaseRiskConfidence.LOW))))
    }
    @Test fun unknownModelVersionRequiresPolicyReview() {
        assertEquals(RiskAlertHoldReason.MODEL_NOT_QUALIFIED, reason(assess(evidence(scope = alertScope(version = "FUTURE_V6")))))
    }
    @Test fun primaryAndBotrytisDoNotAcquireInventedThresholds() {
        for (type in listOf(DiseaseRiskModelType.DOWNY_MILDEW_PRIMARY, DiseaseRiskModelType.BOTRYTIS))
            assertEquals(RiskAlertHoldReason.MODEL_NOT_QUALIFIED, reason(assess(evidence(scope = alertScope(type = type)))))
    }
    @Test fun forecastCannotBeMisrepresentedAsHistoricalConditions() {
        val old = evidence()
        val forecast = RiskAlertEvidence.capture(old.scope, old.window, old.inputFingerprint, old.result, RiskAlertEvidenceOrigin.FORECAST)
        assertEquals(RiskAlertHoldReason.FORECAST_NOT_QUALIFIED, reason(assess(forecast)))
    }
    @Test fun onlyCompatibleEventsAreAccepted() {
        assertEquals(RiskAlertHoldReason.INCONSISTENT_EVENT, reason(assess(evidence(event = DiseaseRiskEvent.PRIMARY_INFECTION_CONDITIONS))))
    }
    @Test fun elevatedRiskRequiresAnEvent() {
        assertEquals(RiskAlertHoldReason.INCONSISTENT_EVENT, reason(assess(evidence(event = null))))
    }
    @Test fun lowAndNoneArePolicyNegativesRatherThanDiseaseCures() {
        for (risk in listOf(DiseaseRiskLevel.NONE, DiseaseRiskLevel.LOW))
            assertIs<RiskAlertAssessment.Negative>(assess(evidence(level = risk, event = null)))
    }
    @Test fun moderateAndHighHaveExplicitNonCriticalSeverity() {
        assertEquals(AlertSeverity.MEDIUM, assertIs<RiskAlertAssessment.Positive>(assess(evidence(level = DiseaseRiskLevel.MODERATE))).severity)
        assertEquals(AlertSeverity.HIGH, assertIs<RiskAlertAssessment.Positive>(assess(evidence())).severity)
    }
    @Test fun allReviewedEnvironmentalModelFamiliesHavePinnedVersions() {
        val cases = listOf(
            Triple(DiseaseRiskModelType.DOWNY_MILDEW_SECONDARY, "DOWNY_SECONDARY_GROWCARE_V5", DiseaseRiskEvent.SECONDARY_SPORULATION_CONDITIONS),
            Triple(DiseaseRiskModelType.POWDERY_MILDEW_ASCOSPORE, "POWDERY_ASCOSPORE_HOURLY_SUBSET_V2", DiseaseRiskEvent.ASCOSPORE_RELEASE_CONDITIONS),
            Triple(DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS, "UC_DAVIS_GUBLER_THOMAS_HOURLY_REVISED_V2", DiseaseRiskEvent.CONIDIAL_RISK_UPDATED))
        for ((type, version, event) in cases)
            assertIs<RiskAlertAssessment.Positive>(assess(evidence(scope = alertScope(type = type, version = version), event = event)))
    }
}

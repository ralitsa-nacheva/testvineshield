package com.rncoding.testvineshield.core.domain.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.AlertSeverity

sealed interface RiskAlertAssessment {
    val evidence: RiskAlertEvidence
    val canonicalKey: String get() = canonicalFields(listOf(evidence.canonicalKey, when (this) {
        is Positive -> "positive:${severity.name}"
        is Negative -> "negative"
        is Unavailable -> "unavailable:${reason.name}"
    }))
    data class Positive(override val evidence: RiskAlertEvidence, val severity: AlertSeverity) : RiskAlertAssessment
    data class Negative(override val evidence: RiskAlertEvidence) : RiskAlertAssessment
    data class Unavailable(override val evidence: RiskAlertEvidence, val reason: RiskAlertHoldReason) : RiskAlertAssessment
}
enum class RiskAlertHoldReason {
    AUTOMATION_NOT_ENABLED, MONITORING_DISABLED, FORECAST_NOT_QUALIFIED, MODEL_NOT_QUALIFIED,
    INCOMPLETE_OR_UNSUPPORTED_EVALUATION, LOW_CONFIDENCE, INCONSISTENT_EVENT
}

/** Provisional environmental-condition policy, not diagnosis, crop loss or spray advice. */
object RiskAlertPolicy {
    /** Advance when alert admissibility/severity/authorization rules change; never reuse an old identity. */
    const val CONSENT_VERSION = "risk-alert-consent-v1"

    fun assess(evidence: RiskAlertEvidence, monitoringEnabled: Boolean,
        automaticAlertsEnabled: Boolean = false): RiskAlertAssessment {
        fun hold(reason: RiskAlertHoldReason) = RiskAlertAssessment.Unavailable(evidence, reason)
        if (!automaticAlertsEnabled) return hold(RiskAlertHoldReason.AUTOMATION_NOT_ENABLED)
        if (!monitoringEnabled) return hold(RiskAlertHoldReason.MONITORING_DISABLED)
        if (evidence.origin != RiskAlertEvidenceOrigin.HISTORICAL_ESTIMATE)
            return hold(RiskAlertHoldReason.FORECAST_NOT_QUALIFIED)
        val result = evidence.result
        val events = when (result.modelType) {
            DiseaseRiskModelType.DOWNY_MILDEW_SECONDARY -> if (result.modelVersion == "DOWNY_SECONDARY_GROWCARE_V5")
                setOf(DiseaseRiskEvent.SECONDARY_SPORULATION_CONDITIONS, DiseaseRiskEvent.SECONDARY_INFECTION_CONDITIONS) else null
            DiseaseRiskModelType.POWDERY_MILDEW_ASCOSPORE -> if (result.modelVersion == "POWDERY_ASCOSPORE_HOURLY_SUBSET_V2")
                setOf(DiseaseRiskEvent.ASCOSPORE_RELEASE_CONDITIONS, DiseaseRiskEvent.ASCOSPORE_INFECTION_CONDITIONS) else null
            DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS -> if (result.modelVersion == "UC_DAVIS_GUBLER_THOMAS_HOURLY_REVISED_V2")
                setOf(DiseaseRiskEvent.CONIDIAL_RISK_INITIATED, DiseaseRiskEvent.CONIDIAL_RISK_UPDATED) else null
            // Soil evidence and a qualified Botrytis interpretation/threshold remain unavailable.
            DiseaseRiskModelType.DOWNY_MILDEW_PRIMARY, DiseaseRiskModelType.BOTRYTIS -> null
        } ?: return hold(RiskAlertHoldReason.MODEL_NOT_QUALIFIED)
        if (result.evaluationStatus != DiseaseRiskEvaluationStatus.CALCULATED)
            return hold(RiskAlertHoldReason.INCOMPLETE_OR_UNSUPPORTED_EVALUATION)
        if (result.confidence == DiseaseRiskConfidence.LOW) return hold(RiskAlertHoldReason.LOW_CONFIDENCE)
        if (result.event != null && result.event !in events) return hold(RiskAlertHoldReason.INCONSISTENT_EVENT)
        return when (result.riskLevel) {
            DiseaseRiskLevel.NONE, DiseaseRiskLevel.LOW -> RiskAlertAssessment.Negative(evidence)
            DiseaseRiskLevel.MODERATE, DiseaseRiskLevel.HIGH -> {
                if (result.event == null) hold(RiskAlertHoldReason.INCONSISTENT_EVENT)
                else RiskAlertAssessment.Positive(evidence, if (result.riskLevel == DiseaseRiskLevel.HIGH)
                    AlertSeverity.HIGH else AlertSeverity.MEDIUM)
            }
        }
    }
}

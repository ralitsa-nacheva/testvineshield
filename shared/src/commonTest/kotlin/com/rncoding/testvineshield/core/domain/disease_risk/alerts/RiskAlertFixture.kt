package com.rncoding.testvineshield.core.domain.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.*

internal fun alertScope(owner: Long = 1, type: DiseaseRiskModelType = DiseaseRiskModelType.DOWNY_MILDEW_SECONDARY,
    version: String = "DOWNY_SECONDARY_GROWCARE_V5") = RiskAlertScope(owner, 2, 3, 4, type, version, "a".repeat(64), "generation-1")
internal fun evidence(endHour: Long = 24, level: DiseaseRiskLevel = DiseaseRiskLevel.HIGH,
    status: DiseaseRiskEvaluationStatus = DiseaseRiskEvaluationStatus.CALCULATED,
    confidence: DiseaseRiskConfidence = DiseaseRiskConfidence.MODERATE,
    event: DiseaseRiskEvent? = DiseaseRiskEvent.SECONDARY_INFECTION_CONDITIONS,
    digest: String = "b".repeat(64), scope: RiskAlertScope = alertScope(),
    factors: List<DiseaseRiskFactor> = emptyList(), native: Double? = null,
    calculatedAt: Long = endHour * 3_600_000L + 1
): RiskAlertEvidence = RiskAlertEvidence.capture(scope, RiskAlertWindow((endHour - 24) * 3_600_000L, endHour * 3_600_000L),
    digest, DiseaseRiskResult(scope.diseaseId, scope.vineyardId, scope.blockId, calculatedAt,
        scope.modelType, scope.modelVersion, status, level, confidence, event, native, factors))
internal fun assess(evidence: RiskAlertEvidence) = RiskAlertPolicy.assess(evidence, true, true)
internal fun active() = RiskAlertLifecycle.apply(null, assess(evidence()), null).state

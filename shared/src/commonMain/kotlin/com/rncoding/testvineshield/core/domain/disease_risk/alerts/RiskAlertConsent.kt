package com.rncoding.testvineshield.core.domain.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import kotlinx.datetime.LocalDate

/** Expected recipe from the trusted configuration/model capture, not caller authority. */
data class RiskAlertConsentScope(
    val ownerId: Long, val vineyardId: Long, val blockId: Long, val diseaseId: Long,
    val modelType: DiseaseRiskModelType, val modelVersion: String, val monitoringStartDate: LocalDate
) {
    init {
        require(listOf(ownerId, vineyardId, blockId, diseaseId).all { it > 0 })
        require(modelVersion.isNotBlank() && modelVersion.encodeToByteArray(throwOnInvalidSequence=true).size <= 128)
    }
}

enum class RiskAlertConsentAction { USER_DECISION, MONITORING_CHANGED, VINEYARD_CHANGED, MODEL_CHANGED, CATALOGUE_CHANGED }

/** Missing decisions are OFF. Stored grant and current recipe eligibility remain distinct. */
@ConsistentCopyVisibility
data class RiskAlertConsentSnapshot internal constructor(
    val revision: Long,
    val granted: Boolean,
    val effective: Boolean,
    val updatedBy: Long?,
    val updatedAt: Long?,
    val lastAction: RiskAlertConsentAction?
)

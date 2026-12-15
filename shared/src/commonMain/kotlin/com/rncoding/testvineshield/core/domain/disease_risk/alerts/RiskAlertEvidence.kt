package com.rncoding.testvineshield.core.domain.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.*

/** A monitoring stream; fingerprints must be captured/rechecked by the persistence boundary. */
data class RiskAlertScope(
    val ownerId: Long,
    val vineyardId: Long,
    val blockId: Long,
    val diseaseId: Long,
    val modelType: DiseaseRiskModelType,
    val modelVersion: String,
    val configurationFingerprint: String,
    val weatherGeneration: String
) {
    init {
        require(listOf(ownerId, vineyardId, blockId, diseaseId).all { it > 0 })
        require(modelVersion.isNotBlank() && modelVersion.length <= 128)
        require(configurationFingerprint.isSha256())
        require(weatherGeneration.isNotBlank() && weatherGeneration.length <= 128)
    }
    val canonicalKey: String get() = canonicalFields(listOf("risk-alert-stream-v1", ownerId.toString(),
        vineyardId.toString(), blockId.toString(), diseaseId.toString(), modelType.name, modelVersion,
        configurationFingerprint, weatherGeneration))
}

data class RiskAlertWindow(val startInclusive: Long, val endExclusive: Long) {
    init {
        require(startInclusive >= 0 && endExclusive > startInclusive)
        require((endExclusive - startInclusive) % 3_600_000L == 0L)
    }
}

enum class RiskAlertEvidenceOrigin { HISTORICAL_ESTIMATE, FORECAST }

/** An immutable copy of the decision inputs needed here, not proof of ownership or input authenticity. */
class RiskAlertEvidence private constructor(
    val scope: RiskAlertScope,
    val window: RiskAlertWindow,
    val inputFingerprint: String,
    val origin: RiskAlertEvidenceOrigin,
    val result: DiseaseRiskResult,
    val canonicalKey: String
) {
    companion object {
        fun capture(scope: RiskAlertScope, window: RiskAlertWindow, inputFingerprint: String,
            result: DiseaseRiskResult, origin: RiskAlertEvidenceOrigin = RiskAlertEvidenceOrigin.HISTORICAL_ESTIMATE
        ): RiskAlertEvidence {
            require(inputFingerprint.isSha256())
            require(result.vineyardId == scope.vineyardId && result.blockId == scope.blockId &&
                result.diseaseId == scope.diseaseId && result.modelType == scope.modelType &&
                result.modelVersion == scope.modelVersion)
            require(result.calculatedAt >= window.endExclusive)
            require(result.nativeRiskValue?.isFinite() != false)
            require(result.factors.size <= 64 && result.factors.all {
                it.name.isNotBlank() && it.name.length <= 128 && (it.unit?.length ?: 0) <= 64 &&
                    it.value?.isFinite() != false
            })
            val snapshot = result.copy(factors = result.factors.map { it.copy() })
            val factors = snapshot.factors.map {
                canonicalFields(listOf(it.name, numericIdentity(it.value), nullableIdentity(it.unit),
                    it.satisfied?.toString() ?: "unknown"))
            }.sorted()
            val key = canonicalFields(listOf("risk-alert-evidence-v1", scope.canonicalKey,
                window.startInclusive.toString(), window.endExclusive.toString(), inputFingerprint, origin.name,
                result.evaluationStatus.name, result.riskLevel.name, result.confidence.name,
                result.event?.name ?: "none", numericIdentity(result.nativeRiskValue)) + factors)
            // calculatedAt is observation metadata, not retry/incident identity.
            return RiskAlertEvidence(scope, window, inputFingerprint, origin, snapshot, key)
        }
    }
}

private fun numericIdentity(value: Double?): String = when {
    value == null -> "unknown"
    value == 0.0 -> "0"
    else -> value.toBits().toString(16)
}
private fun nullableIdentity(value: String?): String = if (value == null) "N" else "S$value"
internal fun canonicalFields(values: List<String>): String = values.joinToString("") {
    "${it.encodeToByteArray(throwOnInvalidSequence = true).size}:$it"
}
private fun String.isSha256(): Boolean = length == 64 && all { it in '0'..'9' || it in 'a'..'f' }

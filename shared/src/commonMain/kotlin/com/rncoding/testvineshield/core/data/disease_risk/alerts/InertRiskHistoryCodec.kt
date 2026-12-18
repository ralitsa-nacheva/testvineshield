package com.rncoding.testvineshield.core.data.disease_risk.alerts

internal enum class InertRiskHistoryKind { JOURNAL, CONSENT, ATTEMPT, INPUT_FAILURE }
internal data class InertRiskHistoryOrigin(val kind:InertRiskHistoryKind,val ownerId:Long,val key:String)

/** Caller must explicitly permit format kinds for its payload version. No live-state decoder. */
internal object InertRiskHistoryCodec {
    fun validate(body:String,permittedKinds:Set<InertRiskHistoryKind>):InertRiskHistoryOrigin = when {
        body.startsWith("{\"version\":1,") -> {
            require(InertRiskHistoryKind.JOURNAL in permittedKinds)
            val origin=RiskAlertHistoryCodec.validate(body)
            InertRiskHistoryOrigin(InertRiskHistoryKind.JOURNAL,origin.ownerId,origin.streamKey)
        }
        body.startsWith("{\"version\":2,\"kind\":\"CONSENT_HISTORY\",") -> {
            require(InertRiskHistoryKind.CONSENT in permittedKinds)
            val origin=RiskConsentHistoryCodec.validate(body)
            InertRiskHistoryOrigin(InertRiskHistoryKind.CONSENT,origin.ownerId,origin.key)
        }
        body.startsWith("{\"version\":3,\"kind\":\"ATTEMPT_HISTORY\",") -> {
            require(InertRiskHistoryKind.ATTEMPT in permittedKinds)
            val origin=RiskAttemptHistoryCodec.validate(body)
            InertRiskHistoryOrigin(InertRiskHistoryKind.ATTEMPT,origin.ownerId,origin.key)
        }
        body.startsWith("{\"version\":4,\"kind\":\"INPUT_FAILURE_HISTORY\",") -> {
            require(InertRiskHistoryKind.INPUT_FAILURE in permittedKinds)
            val origin=RiskInputFailureHistoryCodec.validate(body)
            InertRiskHistoryOrigin(InertRiskHistoryKind.INPUT_FAILURE,origin.ownerId,origin.key)
        }
        else -> error("Unsupported inert risk history format.")
    }
}

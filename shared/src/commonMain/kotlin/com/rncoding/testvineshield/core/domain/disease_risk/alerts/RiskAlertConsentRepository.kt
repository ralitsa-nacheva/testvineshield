package com.rncoding.testvineshield.core.domain.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import com.rncoding.testvineshield.core.domain.error.*

/** A process-local confirmation. Implementations retain original session authority; never persist it. */
abstract class PreparedRiskAlertConsent {
    abstract val scope:RiskAlertConsentScope
    abstract val snapshot:RiskAlertConsentSnapshot
}
enum class RiskAlertConsentChange { APPLIED, UNCHANGED, STALE, EXPIRED }
interface RiskAlertConsentRepository {
    /** Null means the requested owned monitoring scope/model is unavailable. No decision is created. */
    suspend fun prepare(ownerId:Long,vineyardId:Long,blockId:Long,diseaseId:Long,modelType:DiseaseRiskModelType):Result<PreparedRiskAlertConsent?,AppError>
    /** Single-use, explicit decision; actor/time/recipe come from trusted services, never UI fields. */
    suspend fun decide(prepared:PreparedRiskAlertConsent,enabled:Boolean):Result<RiskAlertConsentChange,AppError>
}

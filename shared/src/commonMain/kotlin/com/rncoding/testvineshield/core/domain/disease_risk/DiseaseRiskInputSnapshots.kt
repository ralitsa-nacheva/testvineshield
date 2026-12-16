package com.rncoding.testvineshield.core.domain.disease_risk

/** Issuer-owned capture. Result access does not authorize an actor or enable alert generation. */
abstract class DiseaseRiskInputSnapshot {
    abstract val loadedState: DiseaseRiskPersistence.StateLoadResult
    abstract val inputResult: DiseaseRiskInputResult?
}

interface DiseaseRiskInputSnapshots {
    suspend fun capture(model:DiseaseRiskModel,vineyardId:Long,blockId:Long,diseaseId:Long,calculatedAt:Long):DiseaseRiskInputSnapshot
    /** Single-use commit; false means stale/foreign/consumed capture and performs no writes. */
    suspend fun commit(snapshot:DiseaseRiskInputSnapshot,evaluation:DiseaseRiskModelEvaluation):Boolean
}

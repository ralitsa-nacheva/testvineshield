package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.data.disease_risk.DiseaseRiskStateCodec
import com.rncoding.testvineshield.core.domain.disease_risk.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Production evaluation/state writes on the caller's SAME transaction connection.
 * Does not begin/commit, authorize a session, prove inputs or enable automatic alerts.
 * The owning Room transaction or journal store must roll back on every exception/cancellation.
 */
internal class RiskEvaluationSqlWriter(private val codec: DiseaseRiskStateCodec) {
    suspend fun write(sql: RiskAlertJournalSql, evaluation: DiseaseRiskModelEvaluation): Long {
        val r=evaluation.result
        require(r.evaluationStatus!=DiseaseRiskEvaluationStatus.MODEL_STATE_ERROR)
        require(listOf(r.vineyardId,r.blockId,r.diseaseId).all { it>0 } && r.calculatedAt>=0)
        require(r.modelVersion.isNotBlank() && r.modelVersion.length<=128)
        require(r.nativeRiskValue?.isFinite()!=false)
        // Validate the actual serialized state before the first write. Do not persist a state
        // that the production loader would immediately reject on the next evaluation.
        val state=evaluation.nextState?.let { value ->
            codec.encode(r.modelType,value).also { encoded ->
                val decoded=codec.decode(r.modelType,encoded.stateType,encoded.statePayload)
                require(decoded is DiseaseRiskStateCodec.DecodeResult.Success && decoded.state==value) {
                    "Model state is not a valid lossless codec round trip"
                }
            }
        }
        currentCoroutineContext().ensureActive()
        sql.statement("""INSERT INTO disease_risk_evaluation(vineyard_id,block_id,disease_id,calculated_at,
            model_type,model_version,evaluation_status,risk_level,confidence,event,native_risk_value)
            VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11)""") { s ->
            s.bindJournal(arrayOf<Any?>(r.vineyardId,r.blockId,r.diseaseId,r.calculatedAt,r.modelType.name,
                r.modelVersion,r.evaluationStatus.name,r.riskLevel.name,r.confidence.name,r.event?.name))
            if(r.nativeRiskValue==null) s.bindNull(11) else s.bindDouble(11,r.nativeRiskValue)
            check(!s.step())
        }
        val id=sql.statement("SELECT last_insert_rowid()") { check(it.step());it.getLong(0).also { n -> check(n>0) } }
        currentCoroutineContext().ensureActive()
        if(state!=null) sql.execute("""INSERT INTO disease_risk_model_state(vineyard_id,block_id,disease_id,
            model_type,model_version,state_type,state_payload,updated_at) VALUES(?1,?2,?3,?4,?5,?6,?7,?8)
            ON CONFLICT(vineyard_id,block_id,disease_id,model_type) DO UPDATE SET
            model_version=excluded.model_version,state_type=excluded.state_type,
            state_payload=excluded.state_payload,updated_at=excluded.updated_at""",
            r.vineyardId,r.blockId,r.diseaseId,r.modelType.name,r.modelVersion,state.stateType,state.statePayload,r.calculatedAt)
        // A null next state intentionally leaves the existing state untouched, matching the DAO path.
        currentCoroutineContext().ensureActive()
        return id
    }
}

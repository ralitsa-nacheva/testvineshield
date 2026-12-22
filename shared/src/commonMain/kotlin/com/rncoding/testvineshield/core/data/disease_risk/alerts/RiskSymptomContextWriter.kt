package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskEvaluationCoordinator
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.security.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class SymptomEditScope(val ownerId:Long,val vineyardId:Long,val blockId:Long,
    val occurrenceId:Long,val expectedUpdatedAt:Long)
internal interface SymptomContextWrites {
    suspend fun write(scope:SymptomEditScope,mutation:suspend()->Boolean):Boolean
}

/** Existing scoped DAO callbacks only. Original permit before queue, then evaluation gate ->
 * session guard -> one immediate writer for symptom edits, invalidation and derived-state cleanup.
 * Catalogue definitions, parent deletion and reparenting are separate protocols.
 */
internal class RiskSymptomContextWriter(
    private val transactions:RiskSnapshotTransactions,private val sessions:SessionManager,
    private val clock:AppClock,private val coordinator:DiseaseRiskEvaluationCoordinator
):SymptomContextWrites {
    private data class Parent(val disease:Long,val updatedAt:Long,val status:String,val selected:Boolean)
    private suspend fun read(sql:RiskAlertJournalSql,q:SymptomEditScope):Parent?=sql.statement("""SELECT o.disease_id,o.updated_at,
        typeof(o.status),length(CAST(o.status AS BLOB)),CAST(o.status AS BLOB),o.occurrence_id=(
        SELECT occurrence_id FROM disease_occurrence WHERE vineyard_id=?2 AND block_id=?3
        AND disease_id=o.disease_id AND status='active' ORDER BY observed_at DESC,occurrence_id DESC LIMIT 1)
        FROM disease_occurrence o JOIN block b ON b.block_id=o.block_id AND b.vineyard_id=o.vineyard_id
        JOIN vineyard v ON v.vineyard_id=b.vineyard_id JOIN disease d ON d.disease_id=o.disease_id
        WHERE o.occurrence_id=?1 AND o.vineyard_id=?2 AND o.block_id=?3 AND v.user_id=?4 AND
        ((d.is_predefined=1 AND d.workspace_id IS NULL) OR
        (d.is_predefined=0 AND d.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id=?4)))""") {s ->
        s.bindJournal(arrayOf<Any?>(q.occurrenceId,q.vineyardId,q.blockId,q.ownerId))
        if(!s.step())null else {
            check(s.getColumnType(0)==1 && s.getColumnType(1)==1 && s.getLong(0)>0 && s.getLong(1)>=0)
            check(s.getText(2)=="text" && s.getLong(3) in 1..16)
            val status=s.getBlob(4).decodeToString(throwOnInvalidSequence=true)
            check(status in setOf("active","monitoring","resolved"))
            Parent(s.getLong(0),s.getLong(1),status,!s.isNull(5) && s.getLong(5)==1L).also {check(!s.step())}
        }
    }
    override suspend fun write(scope:SymptomEditScope,mutation:suspend()->Boolean):Boolean {
        require(listOf(scope.ownerId,scope.vineyardId,scope.blockId,scope.occurrenceId).all {it>0})
        require(scope.expectedUpdatedAt>=0)
        val inherited=currentCoroutineContext()[RiskEvaluationSessionContext]
        if(inherited!=null && inherited.vineyardId!=scope.vineyardId)throw OccurrenceContextAuthorityUnavailable()
        val permit=inherited?.permit ?:run {
            val session=when(val value=sessions.getSession()) {
                is Result.Error ->throw OccurrenceContextAuthorityUnavailable()
                is Result.Success ->value.data ?:throw OccurrenceContextAuthorityUnavailable()
            }
            when(val value=sessions.issueOperationPermit(session.userId)) {
                is Result.Error ->throw OccurrenceContextAuthorityUnavailable()
                is Result.Success ->value.data
            }
        }
        if(permit.userId!=scope.ownerId)throw OccurrenceContextAuthorityUnavailable()
        return coordinator.withExclusiveEvaluation {
            val guarded=sessions.withOperationPermit(permit) {
                transactions.write {sql ->
                    currentCoroutineContext().ensureActive()
                    val parent=read(sql,scope) ?:return@write false
                    if(parent.updatedAt!=scope.expectedUpdatedAt)return@write false
                    var written=false
                    suspend fun change(@Suppress("UNUSED_PARAMETER") same:RiskAlertJournalSql) {
                        written=mutation();currentCoroutineContext().ensureActive()
                        check(read(sql,scope)==parent) {"Symptom mutation changed its occurrence, owner or selection."}
                    }
                    if(!parent.selected || parent.status!="active")change(sql) else {
                        val plan=RiskContextMutationPlanner.select(sql,scope.ownerId,scope.vineyardId,scope.blockId,parent.disease)
                        val changed=if(plan.scopes.isEmpty()) {change(sql);written} else {
                            val at=clock.nowMillis();check(at>=0)
                            val outcome=RiskSourceMutationStore.mutate(sql,scope.ownerId,scope.ownerId,plan.scopes,
                                RiskSourceMutationKind.HOST_EVIDENCE,at,::change)
                            check(written || outcome.changedScopes==0) {"Rejected symptom mutation changed risk sources."}
                            outcome.changedScopes>0
                        }
                        if(changed) {
                            sql.execute("DELETE FROM disease_risk_model_state WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3",scope.vineyardId,scope.blockId,parent.disease)
                            sql.execute("""DELETE FROM disease_risk_evaluation WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND evaluation_id NOT IN (
                                SELECT evaluation_id FROM risk_alert_receipt WHERE evaluation_id IS NOT NULL
                                UNION SELECT evaluation_id FROM risk_alert_attempt WHERE evaluation_id IS NOT NULL)""",scope.vineyardId,scope.blockId,parent.disease)
                            sql.execute("DELETE FROM weather_calculation WHERE vineyard_id=?1",scope.vineyardId)
                            sql.execute("UPDATE disease_alert SET alert_status='invalidated' WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND alert_status='active'",scope.vineyardId,scope.blockId,parent.disease)
                        }
                    }
                    currentCoroutineContext().ensureActive();written
                }
            }
            when(guarded) {
                is Result.Error ->throw OccurrenceContextAuthorityUnavailable()
                is Result.Success ->guarded.data
            }
        }
    }
}

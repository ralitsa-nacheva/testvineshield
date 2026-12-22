package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskEvaluationCoordinator
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.security.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.LocalDate

internal class OccurrenceContextAuthorityUnavailable : IllegalStateException("Occurrence edit authority is unavailable.")
internal data class OccurrenceEditScope(val ownerId:Long,val vineyardId:Long,val blockId:Long,
    val occurrenceId:Long,val expectedUpdatedAt:Long,val updatedAt:Long)
internal sealed interface OccurrenceContextEdit {
    val scope:OccurrenceEditScope
    data class Status(override val scope:OccurrenceEditScope,val status:DiseaseOccurrenceStatus,val curedAt:LocalDate?):OccurrenceContextEdit
    data class Details(override val scope:OccurrenceEditScope,val observedOn:LocalDate,val severity:Int,val notes:String?):OccurrenceContextEdit
}
internal interface OccurrenceContextWrites {suspend fun update(edit:OccurrenceContextEdit):Int}

/** Original permit -> evaluation gate -> session guard -> one immediate writer. The callback is the
 * existing optimistic, scoped generated DAO UPDATE. No creation/deletion/reparenting is authorized.
 */
internal class RiskOccurrenceContextWriter(
    private val transactions:RiskSnapshotTransactions,private val sessions:SessionManager,
    private val clock:AppClock,private val coordinator:DiseaseRiskEvaluationCoordinator,
    private val write:suspend(RiskAlertJournalSql,OccurrenceContextEdit)->Int
):OccurrenceContextWrites {
    private data class Context(val disease:Long,val updatedAt:Long,val status:DiseaseOccurrenceStatus,
        val observedOn:String,val severity:Long,val curedAt:String?) {
        // Current compiled source stamp includes active occurrences' date/severity/status; not notes,
        // cured_at or updated_at. Inactive rows are not risk inputs until reactivated.
        fun input()=if(status==DiseaseOccurrenceStatus.ACTIVE) Pair(observedOn,severity) else null
    }
    private suspend fun read(sql:RiskAlertJournalSql,s:OccurrenceEditScope):Context?=sql.statement("""SELECT o.disease_id,o.updated_at,o.severity,
        typeof(o.status),length(CAST(o.status AS BLOB)),CAST(o.status AS BLOB),
        typeof(o.observed_at),length(CAST(o.observed_at AS BLOB)),CAST(o.observed_at AS BLOB),
        typeof(o.cured_at),length(CAST(o.cured_at AS BLOB)),CAST(o.cured_at AS BLOB)
        FROM disease_occurrence o JOIN block b ON b.block_id=o.block_id AND b.vineyard_id=o.vineyard_id
        JOIN vineyard v ON v.vineyard_id=b.vineyard_id JOIN disease d ON d.disease_id=o.disease_id
        WHERE o.occurrence_id=?1 AND o.vineyard_id=?2 AND o.block_id=?3 AND v.user_id=?4
        AND ((d.is_predefined=1 AND d.workspace_id IS NULL) OR
        (d.is_predefined=0 AND d.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id=?4)))""") {row ->
        row.bindJournal(arrayOf<Any?>(s.occurrenceId,s.vineyardId,s.blockId,s.ownerId))
        if(!row.step())null else {
            check((0..2).all {row.getColumnType(it)==1})
            val disease=row.getLong(0);val updated=row.getLong(1);val severity=row.getLong(2)
            check(disease>0 && updated>=0 && severity in 0..100)
            fun text(i:Int):String? {
                if(row.getText(i)=="null")return null
                check(row.getText(i)=="text" && row.getLong(i+1) in 1..64)
                return row.getBlob(i+2).decodeToString(throwOnInvalidSequence=true)
            }
            val status=DiseaseOccurrenceStatus.fromDbValue(checkNotNull(text(3)))
            val observed=checkNotNull(text(6));check(LocalDate.parse(observed).toString()==observed)
            val cured=text(9);if(cured!=null)check(LocalDate.parse(cured).toString()==cured)
            Context(disease,updated,status,observed,severity,cured).also {check(!row.step())}
        }
    }
    override suspend fun update(edit:OccurrenceContextEdit):Int {
        val scope=edit.scope
        require(listOf(scope.ownerId,scope.vineyardId,scope.blockId,scope.occurrenceId).all {it>0})
        require(scope.expectedUpdatedAt>=0 && scope.updatedAt>=0)
        if(edit is OccurrenceContextEdit.Details)require(edit.severity in 0..100)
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
                    val before=read(sql,scope) ?:return@write 0
                    // Refuse stale drafts before scanning unrelated risk history or invoking the DAO.
                    if(before.updatedAt!=scope.expectedUpdatedAt)return@write 0
                    check(before.updatedAt<Long.MAX_VALUE) {"Occurrence revision timestamp is exhausted."}
                    val next=maxOf(scope.updatedAt,before.updatedAt+1)
                    val proposed=when(edit) {
                        is OccurrenceContextEdit.Status ->before.copy(updatedAt=next,status=edit.status,curedAt=edit.curedAt?.toString())
                        is OccurrenceContextEdit.Details ->before.copy(updatedAt=next,observedOn=edit.observedOn.toString(),severity=edit.severity.toLong())
                    }
                    var affected=0
                    suspend fun change(same:RiskAlertJournalSql) {
                        affected=write(same,edit);check(affected in 0..1)
                        currentCoroutineContext().ensureActive()
                        val after=checkNotNull(read(same,scope)) {"Occurrence edit changed its parent, disease or owner."}
                        check(after==if(affected==0)before else proposed) {"Occurrence edit did not match its requested values."}
                        if(before.input()!=after.input()) {
                            same.execute("DELETE FROM disease_risk_model_state WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3",scope.vineyardId,scope.blockId,before.disease)
                            same.execute("""DELETE FROM disease_risk_evaluation WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND evaluation_id NOT IN (
                                SELECT evaluation_id FROM risk_alert_receipt WHERE evaluation_id IS NOT NULL
                                UNION SELECT evaluation_id FROM risk_alert_attempt WHERE evaluation_id IS NOT NULL)""",scope.vineyardId,scope.blockId,before.disease)
                            same.execute("DELETE FROM weather_calculation WHERE vineyard_id=?1",scope.vineyardId)
                            same.execute("UPDATE disease_alert SET alert_status='invalidated' WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND alert_status='active'",scope.vineyardId,scope.blockId,before.disease)
                        }
                    }
                    if(before.input()==proposed.input())change(sql) else {
                        val plan=RiskContextMutationPlanner.select(sql,scope.ownerId,scope.vineyardId,scope.blockId,before.disease)
                        val at=clock.nowMillis();check(at>=0)
                        if(plan.scopes.isEmpty())change(sql) else RiskSourceMutationStore.mutate(
                            sql,scope.ownerId,scope.ownerId,plan.scopes,RiskSourceMutationKind.HOST_EVIDENCE,at,::change)
                    }
                    currentCoroutineContext().ensureActive();affected
                }
            }
            when(guarded) {
                is Result.Error ->throw OccurrenceContextAuthorityUnavailable()
                is Result.Success ->guarded.data
            }
        }
    }
}

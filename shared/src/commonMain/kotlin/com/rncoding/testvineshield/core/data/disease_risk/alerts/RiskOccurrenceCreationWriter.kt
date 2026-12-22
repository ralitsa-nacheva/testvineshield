package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.datamodels.DiseaseOccurrenceDomainModel
import com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskEvaluationCoordinator
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.security.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal interface OccurrenceCreationWrites {suspend fun create(owner:Long,value:DiseaseOccurrenceDomainModel):Long?}

/** Creation only: original permit before queue, then evaluation gate -> session guard -> one writer.
 * The callback is the existing scoped generated DAO insert, not replacement/upsert or imported SQL.
 */
internal class RiskOccurrenceCreationWriter(
    private val transactions:RiskSnapshotTransactions,private val sessions:SessionManager,
    private val clock:AppClock,private val coordinator:DiseaseRiskEvaluationCoordinator,
    private val insert:suspend(RiskAlertJournalSql,Long,DiseaseOccurrenceDomainModel)->Long?
):OccurrenceCreationWrites {
    private suspend fun available(sql:RiskAlertJournalSql,owner:Long,value:DiseaseOccurrenceDomainModel,block:Long)=sql.statement("""SELECT 1
        FROM block b JOIN vineyard v ON v.vineyard_id=b.vineyard_id JOIN disease d ON d.disease_id=?3
        WHERE v.user_id=?1 AND v.vineyard_id=?2 AND b.block_id=?4 AND
        ((d.is_predefined=1 AND d.workspace_id IS NULL) OR
        (d.is_predefined=0 AND d.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id=?1)))""") {s ->
        s.bindJournal(arrayOf<Any?>(owner,value.vineyardId,value.diseaseId,block));s.step().also {if(it)check(!s.step())}
    }
    override suspend fun create(owner:Long,value:DiseaseOccurrenceDomainModel):Long? {
        require(owner>0 && value.occurrenceId==0L && value.vineyardId>0 && value.diseaseId>0)
        require(value.severity in 0..100 && value.createdAt>=0 && value.updatedAt>=value.createdAt)
        require(value.curedAt==null || value.curedAt>=value.observedAt)
        val block=value.blockId ?:return null
        require(block>0)
        val inherited=currentCoroutineContext()[RiskEvaluationSessionContext]
        if(inherited!=null && inherited.vineyardId!=value.vineyardId)throw OccurrenceContextAuthorityUnavailable()
        val permit=inherited?.permit ?:run {
            val session=when(val read=sessions.getSession()) {
                is Result.Error ->throw OccurrenceContextAuthorityUnavailable()
                is Result.Success ->read.data ?:throw OccurrenceContextAuthorityUnavailable()
            }
            when(val issued=sessions.issueOperationPermit(session.userId)) {
                is Result.Error ->throw OccurrenceContextAuthorityUnavailable()
                is Result.Success ->issued.data
            }
        }
        if(permit.userId!=owner)throw OccurrenceContextAuthorityUnavailable()
        return coordinator.withExclusiveEvaluation {
            val guarded=sessions.withOperationPermit(permit) {
                transactions.write {sql ->
                    currentCoroutineContext().ensureActive()
                    if(!available(sql,owner,value,block))return@write null
                    val previousMax=sql.statement("SELECT max(0,coalesce(max(occurrence_id),0)) FROM disease_occurrence") {s ->
                        check(s.step() && s.getColumnType(0)==1);s.getLong(0).also {check(it<Long.MAX_VALUE && !s.step())}
                    }
                    var created:Long?=null
                    suspend fun create(same:RiskAlertJournalSql) {
                        val id=checkNotNull(insert(same,owner,value)) {"Owned occurrence insertion returned no identity."}
                        check(id>previousMax) {"Occurrence insertion did not return a new generated identity."}
                        currentCoroutineContext().ensureActive()
                        check(available(same,owner,value,block)) {"Occurrence insertion changed its parent or owner."}
                        same.statement("""SELECT 1 FROM disease_occurrence WHERE occurrence_id=?1 AND disease_id=?2
                            AND vineyard_id=?3 AND block_id=?4 AND observed_at COLLATE BINARY IS ?5 AND severity=?6
                            AND status COLLATE BINARY IS ?7 AND cured_at COLLATE BINARY IS ?8 AND created_at=?9
                            AND updated_at=?10 AND notes COLLATE BINARY IS ?11
                            AND typeof(severity)='integer' AND typeof(created_at)='integer' AND typeof(updated_at)='integer'""") {s ->
                            s.bindJournal(arrayOf<Any?>(id,value.diseaseId,value.vineyardId,block,value.observedAt.toString(),value.severity.toLong(),
                                value.status.dbValue,value.curedAt?.toString(),value.createdAt,value.updatedAt,value.notes))
                            check(s.step() && !s.step()) {"Occurrence insertion did not preserve its requested fields."}
                        }
                        if(value.status==DiseaseOccurrenceStatus.ACTIVE) {
                            same.execute("DELETE FROM disease_risk_model_state WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3",value.vineyardId,block,value.diseaseId)
                            same.execute("""DELETE FROM disease_risk_evaluation WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND evaluation_id NOT IN (
                                SELECT evaluation_id FROM risk_alert_receipt WHERE evaluation_id IS NOT NULL
                                UNION SELECT evaluation_id FROM risk_alert_attempt WHERE evaluation_id IS NOT NULL)""",value.vineyardId,block,value.diseaseId)
                            same.execute("DELETE FROM weather_calculation WHERE vineyard_id=?1",value.vineyardId)
                            same.execute("UPDATE disease_alert SET alert_status='invalidated' WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND alert_status='active'",value.vineyardId,block,value.diseaseId)
                        }
                        created=id
                    }
                    if(value.status!=DiseaseOccurrenceStatus.ACTIVE)create(sql) else {
                        val plan=RiskContextMutationPlanner.select(sql,owner,value.vineyardId,block,value.diseaseId)
                        val at=clock.nowMillis();check(at>=0)
                        if(plan.scopes.isEmpty())create(sql) else RiskSourceMutationStore.mutate(
                            sql,owner,owner,plan.scopes,RiskSourceMutationKind.HOST_EVIDENCE,at,::create)
                    }
                    currentCoroutineContext().ensureActive();checkNotNull(created)
                }
            }
            when(guarded) {
                is Result.Error ->throw OccurrenceContextAuthorityUnavailable()
                is Result.Success ->guarded.data
            }
        }
    }
}

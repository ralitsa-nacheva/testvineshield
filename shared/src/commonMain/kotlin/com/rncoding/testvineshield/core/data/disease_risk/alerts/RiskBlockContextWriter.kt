package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.datamodels.BlockDomainModel
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskEvaluationCoordinator
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.security.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class BlockContextAuthorityUnavailable : IllegalStateException("Block edit authority is unavailable.")
internal interface BlockContextWrites { suspend fun update(block: BlockDomainModel): Int }

/** Original permit -> evaluation gate -> session guard -> one confined writer, including the
 * generated DAO update and its existing dated-stage history trigger. No parent transfer/delete.
 */
internal class RiskBlockContextWriter(
    private val transactions: RiskSnapshotTransactions,
    private val sessions: SessionManager,
    private val clock: AppClock,
    private val coordinator: DiseaseRiskEvaluationCoordinator,
    private val write: suspend (RiskAlertJournalSql, BlockDomainModel) -> Int
) : BlockContextWrites {
    private data class Context(val stage: String?, val observedOn: String?)

    private suspend fun read(sql: RiskAlertJournalSql, block: BlockDomainModel, owner: Long): Context? =
        sql.statement("""SELECT typeof(b.phenological_stage),length(CAST(b.phenological_stage AS BLOB)),CAST(b.phenological_stage AS BLOB),
            typeof(b.stage_observed_on),length(CAST(b.stage_observed_on AS BLOB)),CAST(b.stage_observed_on AS BLOB)
            FROM block b JOIN vineyard v ON v.vineyard_id=b.vineyard_id
            WHERE b.block_id=?1 AND b.vineyard_id=?2 AND v.user_id=?3""") { s ->
            s.bindJournal(arrayOf<Any?>(block.blockId, block.vineyardId, owner))
            if (!s.step()) null else {
                fun text(offset: Int, limit: Long): String? {
                    if (s.getText(offset) == "null") return null
                    check(s.getText(offset) == "text" && s.getLong(offset + 1) in 1..limit)
                    return s.getBlob(offset + 2).decodeToString(throwOnInvalidSequence = true)
                }
                Context(text(0, 64), text(3, 32)).also { check(!s.step()) }
            }
        }

    override suspend fun update(block: BlockDomainModel): Int {
        require(block.blockId > 0 && block.vineyardId > 0)
        val proposed = Context(block.phenologicalStage?.dbValue, block.stageObservedOn?.toString())
        val inherited = currentCoroutineContext()[RiskEvaluationSessionContext]
        if (inherited != null && inherited.vineyardId != block.vineyardId) throw BlockContextAuthorityUnavailable()
        val permit = inherited?.permit ?: run {
            val session = when (val value = sessions.getSession()) {
                is Result.Error -> throw BlockContextAuthorityUnavailable()
                is Result.Success -> value.data ?: throw BlockContextAuthorityUnavailable()
            }
            when (val value = sessions.issueOperationPermit(session.userId)) {
                is Result.Error -> throw BlockContextAuthorityUnavailable()
                is Result.Success -> value.data
            }
        }
        return coordinator.withExclusiveEvaluation {
            val guarded = sessions.withOperationPermit(permit) {
                transactions.write { sql ->
                    currentCoroutineContext().ensureActive()
                    val before = read(sql, block, permit.userId) ?: return@write 0
                    var affected = 0
                    suspend fun edit(same: RiskAlertJournalSql) {
                        affected = write(same, block)
                        check(affected in 0..1)
                        currentCoroutineContext().ensureActive()
                        val after = checkNotNull(read(same, block, permit.userId)) { "Block edit changed its parent or owner." }
                        check(after == if (affected == 0) before else proposed) { "Block edit did not match its requested context." }
                        if (after != before) {
                            same.execute("DELETE FROM disease_risk_model_state WHERE vineyard_id=?1 AND block_id=?2", block.vineyardId, block.blockId)
                            same.execute("""DELETE FROM disease_risk_evaluation WHERE vineyard_id=?1 AND block_id=?2 AND evaluation_id NOT IN (
                                SELECT evaluation_id FROM risk_alert_receipt WHERE evaluation_id IS NOT NULL
                                UNION SELECT evaluation_id FROM risk_alert_attempt WHERE evaluation_id IS NOT NULL)""", block.vineyardId, block.blockId)
                            same.execute("DELETE FROM weather_calculation WHERE vineyard_id=?1", block.vineyardId)
                            same.execute("UPDATE disease_alert SET alert_status='invalidated' WHERE vineyard_id=?1 AND block_id=?2 AND alert_status='active'", block.vineyardId, block.blockId)
                        }
                    }
                    if (before == proposed) edit(sql) else {
                        val plan = RiskContextMutationPlanner.select(sql, permit.userId, block.vineyardId, block.blockId)
                        val at = clock.nowMillis(); check(at >= 0)
                        if (plan.scopes.isEmpty()) edit(sql) else RiskSourceMutationStore.mutate(
                            sql, permit.userId, permit.userId, plan.scopes, RiskSourceMutationKind.CONTEXT, at, ::edit
                        )
                    }
                    currentCoroutineContext().ensureActive()
                    affected
                }
            }
            when (guarded) {
                is Result.Error -> throw BlockContextAuthorityUnavailable()
                is Result.Success -> guarded.data
            }
        }
    }
}

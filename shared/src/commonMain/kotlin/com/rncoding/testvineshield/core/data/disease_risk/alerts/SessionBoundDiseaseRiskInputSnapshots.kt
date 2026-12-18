package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.room.RoomDatabase
import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.security.SessionManager
import com.rncoding.testvineshield.core.domain.security.SessionOperationPermit
import kotlinx.coroutines.sync.withLock

/** Session lock precedes every Room lease. Calculation runs between capture and commit. */
class SessionBoundDiseaseRiskInputSnapshots internal constructor(
    private val transactions: RiskSnapshotTransactions,
    private val delegate: RoomDiseaseRiskInputSnapshots,
    private val sessions: SessionManager,
    private val registry:DiseaseRiskModelRegistry,
    private val clock:com.rncoding.testvineshield.core.domain.time.AppClock,
    private val digest:RiskAlertSha256,
    private val startupAttempts:com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertAttemptStartupReconciler
) : DiseaseRiskInputSnapshots {
    constructor(database: RoomDatabase, delegate: RoomDiseaseRiskInputSnapshots, sessions: SessionManager, registry:DiseaseRiskModelRegistry, clock:com.rncoding.testvineshield.core.domain.time.AppClock, digest:RiskAlertSha256, startupAttempts:com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertAttemptStartupReconciler) :
        this(RoomRiskSnapshotTransactions(database), delegate, sessions,registry,clock,digest,startupAttempts)

    private val issuer = Any()
    private class Ticket(val issuer: Any, val permit: SessionOperationPermit, val captured: DiseaseRiskInputSnapshot,val completion:RiskAlertAttemptCompletionStore?,val attempt:RiskAttemptCompletionTicket?) : DiseaseRiskInputSnapshot() {
        val mutex=kotlinx.coroutines.sync.Mutex();var consumed=false
        override val loadedState get() = captured.loadedState
        override val inputResult get() = captured.inputResult
    }

    override suspend fun capture(model: DiseaseRiskModel, vineyardId: Long, blockId: Long, diseaseId: Long, calculatedAt: Long): DiseaseRiskInputSnapshot {
        check(registry.getModel(model.modelType)===model) {"Risk model must be the current registered instance."}
        // Shared boot barrier precedes session acquisition and all capture reader/writer leases.
        startupAttempts.reconcile()
        val original = kotlinx.coroutines.currentCoroutineContext()[com.rncoding.testvineshield.core.domain.security.RiskEvaluationSessionContext]
        if (original != null) check(original.vineyardId == vineyardId) { "Risk authority belongs to another vineyard." }
        // An inherited permit is mandatory when present: never replace revoked worker authority.
        val permit = original?.permit ?: run {
            val session = when (val read = sessions.getSession()) {
                is Result.Error -> error("Risk session could not be read.")
                is Result.Success -> read.data ?: error("An active session is required for risk evaluation.")
            }
            val permit = when (val issued = sessions.issueOperationPermit(session.userId)) {
                is Result.Error -> error("An active session is required for risk evaluation.")
                is Result.Success -> issued.data
            }
            permit
        }
        return when (val guarded = sessions.withOperationPermit(permit) {
            // Room reuses the confined reader; ownership and actual input capture share its snapshot.
            val captured=transactions.read { sql ->
                sql.statement("SELECT user_id FROM vineyard WHERE vineyard_id=?1") { row ->
                    row.bindLong(1, vineyardId)
                    check(row.step() && row.getLong(0) == permit.userId && !row.step()) {
                        "Risk vineyard is unavailable to this session."
                    }
                }
                delegate.capture(model, vineyardId, blockId, diseaseId, calculatedAt)
            }
            check(delegate.recordInputFailure(captured,permit.userId,clock.nowMillis())) {"Risk data changed. Refresh and retry."}
            // Never acquire the writer while the outer reader lease remains held.
            val row=delegate.automationRow(captured,permit.userId,clock.nowMillis(),kotlin.uuid.Uuid.random().toString())
            val completion=if(row!=null)delegate.completionStore(permit.userId,digest) else null
            val attempt=if(row!=null)checkNotNull(completion!!.capture(row,permit.userId)) {"Alert inputs changed before durable capture."} else null
            Ticket(issuer,permit,captured,completion,attempt)
        }) {
            is Result.Error -> error("Risk session authority changed before capture.")
            is Result.Success -> guarded.data
        }
    }

    override suspend fun commit(snapshot: DiseaseRiskInputSnapshot, evaluation: DiseaseRiskModelEvaluation): Boolean {
        val ticket = snapshot as? Ticket ?: return false
        if (ticket.issuer !== issuer) return false
        return ticket.mutex.withLock {
        if(ticket.consumed)return@withLock false
        ticket.consumed=true
        when (val guarded = sessions.withOperationPermit(ticket.permit) {
            // Delegate rechecks source ownership/freshness and writes in its immediate transaction.
            check(registry.getModel(evaluation.result.modelType)?.modelVersion==evaluation.result.modelVersion) {"Registered model changed before completion."}
            if(ticket.attempt!=null) {
                val outcome=checkNotNull(ticket.completion).complete(ticket.attempt,evaluation,ticket.permit.userId,clock.nowMillis())
                outcome==AttemptCompletionOutcome.COMMITTED || outcome==AttemptCompletionOutcome.DUPLICATE
            } else delegate.commit(ticket.captured, evaluation)
        }) {
            is Result.Error -> false
            is Result.Success -> guarded.data
        }
        }
    }
}

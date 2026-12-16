package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.room.RoomDatabase
import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.security.SessionManager
import com.rncoding.testvineshield.core.domain.security.SessionOperationPermit

/** Session lock precedes every Room lease. Calculation runs between capture and commit. */
class SessionBoundDiseaseRiskInputSnapshots internal constructor(
    private val transactions: RiskSnapshotTransactions,
    private val delegate: DiseaseRiskInputSnapshots,
    private val sessions: SessionManager
) : DiseaseRiskInputSnapshots {
    constructor(database: RoomDatabase, delegate: DiseaseRiskInputSnapshots, sessions: SessionManager) :
        this(RoomRiskSnapshotTransactions(database), delegate, sessions)

    private val issuer = Any()
    private class Ticket(val issuer: Any, val permit: SessionOperationPermit, val captured: DiseaseRiskInputSnapshot) : DiseaseRiskInputSnapshot() {
        override val loadedState get() = captured.loadedState
        override val inputResult get() = captured.inputResult
    }

    override suspend fun capture(model: DiseaseRiskModel, vineyardId: Long, blockId: Long, diseaseId: Long, calculatedAt: Long): DiseaseRiskInputSnapshot {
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
            transactions.read { sql ->
                sql.statement("SELECT user_id FROM vineyard WHERE vineyard_id=?1") { row ->
                    row.bindLong(1, vineyardId)
                    check(row.step() && row.getLong(0) == permit.userId && !row.step()) {
                        "Risk vineyard is unavailable to this session."
                    }
                }
                Ticket(issuer, permit, delegate.capture(model, vineyardId, blockId, diseaseId, calculatedAt))
            }
        }) {
            is Result.Error -> error("Risk session authority changed before capture.")
            is Result.Success -> guarded.data
        }
    }

    override suspend fun commit(snapshot: DiseaseRiskInputSnapshot, evaluation: DiseaseRiskModelEvaluation): Boolean {
        val ticket = snapshot as? Ticket ?: return false
        if (ticket.issuer !== issuer) return false
        return when (val guarded = sessions.withOperationPermit(ticket.permit) {
            // Delegate rechecks source ownership/freshness and writes in its immediate transaction.
            delegate.commit(ticket.captured, evaluation)
        }) {
            is Result.Error -> false
            is Result.Success -> guarded.data
        }
    }
}

package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.room.RoomDatabase
import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.*
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.security.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate

/** Session guard -> confined Room lease. No model/network/UI execution while either lock is held. */
class RiskAlertConsentRepositoryImpl internal constructor(
    private val transactions:RiskSnapshotTransactions,
    private val sessions:SessionManager,
    private val registry:DiseaseRiskModelRegistry,
    private val clock:AppClock,
    private val reconciler:RiskAlertConsentRecipeReconcilerImpl
):RiskAlertConsentRepository {
    constructor(database:RoomDatabase,sessions:SessionManager,registry:DiseaseRiskModelRegistry,clock:AppClock,reconciler:RiskAlertConsentRecipeReconcilerImpl):
        this(RoomRiskSnapshotTransactions(database),sessions,registry,clock,reconciler)
    private val issuer=Any()
    private val store=RiskAlertConsentStore()
    private sealed interface Cell {
        data object Null:Cell
        data class Integer(val value:Long):Cell
        data class Real(val bits:Long):Cell
        data class Text(val value:String):Cell
    }
    private data class Recipe(val scope:RiskAlertConsentScope,val context:List<Cell>)
    private class Ticket(val issuer:Any,val permit:SessionOperationPermit,val recipe:Recipe,
        override val snapshot:RiskAlertConsentSnapshot,val createdAt:Long):PreparedRiskAlertConsent() {
        override val scope get()=recipe.scope
        val mutex=Mutex();var used=false
    }
    private suspend fun scope(sql:RiskAlertJournalSql,owner:Long,vineyard:Long,block:Long,disease:Long,type:DiseaseRiskModelType):Recipe? {
        val model=registry.getModel(type) ?: return null
        val columns=listOf("v.latitude","v.longitude","v.time_zone","v.elevation","d.code","d.is_predefined","d.workspace_id","w.owner_user_id","c.enabled")
        val projection=(columns+columns.map {"length(CAST($it AS BLOB))"}+columns.map {"CAST($it AS BLOB)"}).joinToString(",")
        return sql.statement("""SELECT CAST(c.monitoring_start_date AS BLOB),length(CAST(c.monitoring_start_date AS BLOB)),$projection
            FROM disease_risk_monitoring_configuration c
            JOIN vineyard v ON v.vineyard_id=c.vineyard_id
            JOIN block b ON b.block_id=c.block_id AND b.vineyard_id=v.vineyard_id
            JOIN disease d ON d.disease_id=c.disease_id
            LEFT JOIN workspace w ON w.workspace_id=d.workspace_id
            WHERE v.user_id=?1 AND c.vineyard_id=?2 AND c.block_id=?3 AND c.disease_id=?4 AND c.model_type=?5
            AND (d.is_predefined=1 OR d.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id=?1))""") {
            it.bindJournal(arrayOf<Any?>(owner,vineyard,block,disease,type.name))
            if(!it.step()) null else {
                check(it.getColumnType(0)==4 && it.getColumnType(1)==1 && it.getLong(1) in 1..16)
                val date=LocalDate.parse(it.getBlob(0).decodeToString(throwOnInvalidSequence=true))
                val context=columns.indices.map {index ->
                    val column=2+index
                    when(it.getColumnType(column)) {
                        5 -> Cell.Null
                        1 -> Cell.Integer(it.getLong(column))
                        2 -> Cell.Real(it.getDouble(column).also {value ->check(value.isFinite())}.toBits())
                        3 -> {
                            check(it.getLong(column+columns.size) in 0..256)
                            Cell.Text(it.getBlob(column+columns.size*2).decodeToString(throwOnInvalidSequence=true))
                        }
                        else -> error("Unsupported consent context value")
                    }
                }
                check(!it.step())
                Recipe(RiskAlertConsentScope(owner,vineyard,block,disease,type,model.modelVersion,date),context)
            }
        }
    }
    override suspend fun prepare(ownerId:Long,vineyardId:Long,blockId:Long,diseaseId:Long,modelType:DiseaseRiskModelType):Result<PreparedRiskAlertConsent?,AppError> = try {
        require(listOf(ownerId,vineyardId,blockId,diseaseId).all {it>0})
        when(val permit=sessions.issueOperationPermit(ownerId)) {
            is Result.Error -> Result.Error(permit.error)
            is Result.Success -> sessions.withOperationPermit(permit.data) {
                transactions.write {sql ->
                    reconciler.reconcile(sql,ownerId)
                    scope(sql,ownerId,vineyardId,blockId,diseaseId,modelType)?.let {recipe ->
                        val now=clock.nowMillis();check(now>=0)
                        Ticket(issuer,permit.data,recipe,store.read(sql,recipe.scope,ownerId),now)
                    }
                }
            }
        }
    } catch(cancelled:CancellationException) {throw cancelled}
    catch(error:Exception) {Result.Error(DatabaseError.Unknown(DatabaseError.Operation.READ,error))}

    override suspend fun decide(prepared:PreparedRiskAlertConsent,enabled:Boolean):Result<RiskAlertConsentChange,AppError> {
        val ticket=prepared as? Ticket ?: return Result.Success(RiskAlertConsentChange.EXPIRED)
        if(ticket.issuer!==issuer) return Result.Success(RiskAlertConsentChange.EXPIRED)
        return ticket.mutex.withLock {
            if(ticket.used) return@withLock Result.Success(RiskAlertConsentChange.EXPIRED)
            ticket.used=true // Consume even on failure/cancellation/uncertain commit acknowledgement.
            try {
                sessions.withOperationPermit(ticket.permit) {
                    val now=clock.nowMillis()
                    if(now<ticket.createdAt || now-ticket.createdAt>=CONFIRMATION_TTL_MILLIS)
                        RiskAlertConsentChange.EXPIRED
                    else transactions.write {sql ->
                        // Writer acquisition can wait: recheck expiry and obtain the actual decision time here.
                        val actedAt=clock.nowMillis()
                        if(actedAt>=ticket.permit.expiresAt || actedAt<ticket.createdAt || actedAt-ticket.createdAt>=CONFIRMATION_TTL_MILLIS)
                            return@write RiskAlertConsentChange.EXPIRED
                        reconciler.reconcile(sql,ticket.permit.userId)
                        val old=ticket.scope
                        val current=scope(sql,old.ownerId,old.vineyardId,old.blockId,old.diseaseId,old.modelType)
                        if(current!=ticket.recipe) RiskAlertConsentChange.STALE
                        else when(store.decide(sql,old,ticket.permit.userId,ticket.snapshot.revision,enabled,actedAt).outcome) {
                            ConsentWriteOutcome.APPLIED -> RiskAlertConsentChange.APPLIED
                            ConsentWriteOutcome.NO_CHANGE -> RiskAlertConsentChange.UNCHANGED
                            ConsentWriteOutcome.STALE_CONFIGURATION,ConsentWriteOutcome.STALE_REVISION -> RiskAlertConsentChange.STALE
                        }
                    }
                }
            } catch(cancelled:CancellationException) {throw cancelled}
            catch(error:Exception) {Result.Error(DatabaseError.Unknown(DatabaseError.Operation.UPDATE,error))}
        }
    }
    companion object { const val CONFIRMATION_TTL_MILLIS=60_000L }
}

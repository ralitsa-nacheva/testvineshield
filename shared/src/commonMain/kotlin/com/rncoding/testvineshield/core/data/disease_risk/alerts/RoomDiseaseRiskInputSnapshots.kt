package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.room.RoomDatabase
import com.rncoding.testvineshield.core.data.disease_risk.DiseaseRiskStateCodec
import com.rncoding.testvineshield.core.domain.disease_risk.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Real data freshness boundary. Session/worker authority and automation consent remain caller concerns. */
class RoomDiseaseRiskInputSnapshots internal constructor(
    private val transactions:RiskSnapshotTransactions,
    private val factory:DiseaseRiskInputFactory,
    private val persistence:DiseaseRiskPersistence,
    private val codec:DiseaseRiskStateCodec
):DiseaseRiskInputSnapshots {
    constructor(database:RoomDatabase,inputFactory:DiseaseRiskInputFactory,persistence:DiseaseRiskPersistence,stateCodec:DiseaseRiskStateCodec):
        this(RoomRiskSnapshotTransactions(database),inputFactory,persistence,stateCodec)
    private val issuer=Any()
    private val writer=RiskEvaluationSqlWriter(codec)
    private class Ticket(val issuer:Any,val type:DiseaseRiskModelType,val version:String,val vineyard:Long,val block:Long,val disease:Long,
        val time:Long,override val loadedState:DiseaseRiskPersistence.StateLoadResult,input:DiseaseRiskInputResult?,
        val start:Long?,val end:Long?,val stamp:String,val owner:Long,val consentRevision:Long?,val previousType:String?,val previousPayload:String?,val failureReason:com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason?,val failureWindow:Pair<Long,Long>?,val failureStamp:String?,val failureStreams:List<ObservedRiskGapStream>,val failureKind:RiskInputFailureKind?,val failureKey:String?):DiseaseRiskInputSnapshot() {
        val mutex=Mutex();var consumed=false
        // Freeze the exact mapped/enriched input now, before model execution. Future attempt persistence uses this body.
        private val unavailableInput=input.takeUnless {it is DiseaseRiskInputResult.Success}
        val capturedInput=(input as? DiseaseRiskInputResult.Success)?.input?.let(RiskCapturedInputCodec::encode)
        override val inputResult:DiseaseRiskInputResult? get()=capturedInput?.let {
            DiseaseRiskInputResult.Success(RiskCapturedInputCodec.decode(it))
        } ?: unavailableInput
    }
    override suspend fun capture(model:DiseaseRiskModel,vineyardId:Long,blockId:Long,diseaseId:Long,calculatedAt:Long):DiseaseRiskInputSnapshot = transactions.read { sql ->
        currentCoroutineContext().ensureActive();require(calculatedAt>=0)
        // Check scope and bound state/host source cells before the existing DAO providers read them.
        RiskInputSourceStamp(sql).capture(vineyardId,blockId,diseaseId,model.modelType,null,null)
        val loaded=persistence.loadState(vineyardId,blockId,diseaseId,model)
        val canBuild=loaded is DiseaseRiskPersistence.StateLoadResult.Loaded || loaded==DiseaseRiskPersistence.StateLoadResult.NotFound
        val trace=RiskInputWindowTrace()
        val input=if(canBuild) copyInput(kotlinx.coroutines.withContext(trace) {factory.createInput(model.modelType,diseaseId,vineyardId,blockId,calculatedAt,
            (loaded as? DiseaseRiskPersistence.StateLoadResult.Loaded)?.state)}) else null
        trace.window?.let {require(it.second<=calculatedAt) {"Factory requested a future weather window."}}
        val weather=(input as? DiseaseRiskInputResult.Success)?.input?.hourlyWeather
        val start=weather?.firstOrNull()?.timestamp
        val end=weather?.lastOrNull()?.timestamp?.also { require(it<=Long.MAX_VALUE-3_600_000L) }?.plus(3_600_000L)
        if(input is DiseaseRiskInputResult.Success) require(start!=null && end!=null && start>=0 && end>start && end<=calculatedAt) { "Risk input weather bounds are invalid." }
        val stamp=RiskInputSourceStamp(sql).capture(vineyardId,blockId,diseaseId,model.modelType,start,end)
        val owner=sql.statement("SELECT user_id FROM vineyard WHERE vineyard_id=?1") {s ->s.bindLong(1,vineyardId);check(s.step());s.getLong(0).also {check(it>0 && !s.step())}}
        val successful=(input as? DiseaseRiskInputResult.Success)?.input
        val consent=successful?.monitoringStartDate?.let {date ->
            RiskAlertConsentStore().read(sql,com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertConsentScope(owner,vineyardId,blockId,diseaseId,model.modelType,model.modelVersion,date),owner)
        }
        val failureKind=RiskInputFailureStore.kind(loaded,input)
        val previous=if(consent?.effective==true || failureKind!=null) sql.statement("SELECT CAST(state_type AS BLOB),CAST(state_payload AS BLOB) FROM disease_risk_model_state WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND model_type=?4") {s ->
            s.bindJournal(arrayOf<Any?>(vineyardId,blockId,diseaseId,model.modelType.name));if(!s.step())null else Pair(s.getBlob(0).decodeToString(throwOnInvalidSequence=true),s.getBlob(1).decodeToString(throwOnInvalidSequence=true)).also {check(!s.step())}
        } else null
        val failure=RiskInputGapStore.reason(loaded,input)
        val failureWindow=trace.window
        val failureStamp=if(failure!=null) RiskInputSourceStamp(sql).capture(vineyardId,blockId,diseaseId,model.modelType,failureWindow?.first,failureWindow?.second) else null
        val failureStreams=if(failure!=null) RiskInputGapStore.observe(sql,owner,vineyardId,blockId,diseaseId,model.modelType) else emptyList()
        Ticket(issuer,model.modelType,model.modelVersion,vineyardId,blockId,diseaseId,calculatedAt,loaded,input,start,end,stamp,owner,consent?.takeIf {it.effective}?.revision,previous?.first,previous?.second,failure,failureWindow,failureStamp,failureStreams,failureKind,if(failureKind!=null)kotlin.uuid.Uuid.random().toString() else null)
    }
    /** Original owner permit is held by the wrapper; no write while its input reader is leased. */
    internal suspend fun recordInputFailure(snapshot:DiseaseRiskInputSnapshot,owner:Long,actedAt:Long):Boolean {
        val ticket=snapshot as? Ticket ?:return false
        check(ticket.issuer===issuer && ticket.owner==owner)
        val reason=ticket.failureReason ?:return true
        return transactions.write {sql ->
            val window=ticket.failureWindow
            val fresh=RiskInputSourceStamp(sql).capture(ticket.vineyard,ticket.block,ticket.disease,ticket.type,window?.first,window?.second)
            val effect=if(fresh!=ticket.failureStamp) "STALE_SOURCE" else if(RiskInputGapStore.apply(sql,owner,ticket.vineyard,ticket.block,ticket.disease,ticket.type,ticket.time,actedAt,reason,ticket.failureStreams)) "PROTECTED" else "STALE_CURSOR"
            val row=listOf(ticket.failureKey!!,owner.toString(),ticket.vineyard.toString(),ticket.block.toString(),ticket.disease.toString(),ticket.type.name,ticket.version,RiskAlertConsentPolicy.VERSION,ticket.time.toString(),actedAt.toString(),ticket.failureKind!!.name,window?.first?.toString(),window?.second?.toString(),ticket.failureStamp!!,ticket.previousType,ticket.previousPayload,owner.toString(),effect)
            RiskInputFailureStore.insert(sql,row)
            effect=="PROTECTED"
        }
    }
    /** Called after the confined reader has closed, while the original session guard is still held. */
    internal fun automationRow(snapshot:DiseaseRiskInputSnapshot,owner:Long,capturedAt:Long,key:String):List<String?>? {
        val t=snapshot as? Ticket ?:error("Foreign capture")
        check(t.issuer===issuer && t.owner==owner)
        val revision=t.consentRevision ?:return null
        val body=t.capturedInput ?:return null
        require(capturedAt>=t.time) {"Capture clock precedes requested calculation."}
        return listOf(key,owner.toString(),t.vineyard.toString(),t.block.toString(),t.disease.toString(),t.type.name,t.version,
            RiskAlertConsentPolicy.VERSION,revision.toString(),capturedAt.toString(),t.time.toString(),t.start!!.toString(),t.end!!.toString(),body,t.stamp,t.previousType,t.previousPayload,"1","CAPTURED",null,null)
    }
    internal fun completionStore(owner:Long,digest:RiskAlertSha256)=RiskAlertAttemptCompletionStore(object:RiskAlertJournalDatabase {
        override suspend fun <T> transaction(block:suspend RiskAlertJournalSql.()->T):T=transactions.write {sql ->block(sql)}
    },{resourceOwner,actor ->resourceOwner==owner && actor==owner},digest,codec)
    override suspend fun commit(snapshot:DiseaseRiskInputSnapshot,evaluation:DiseaseRiskModelEvaluation):Boolean {
        val ticket=snapshot as? Ticket ?: return false
        if(ticket.issuer!==issuer) return false
        return ticket.mutex.withLock {
            if(ticket.consumed) return@withLock false
            ticket.consumed=true
            val r=evaluation.result
            require(r.vineyardId==ticket.vineyard && r.blockId==ticket.block && r.diseaseId==ticket.disease &&
                r.modelType==ticket.type && r.modelVersion==ticket.version && r.calculatedAt==ticket.time) { "Evaluation differs from captured request." }
            if(ticket.inputResult !is DiseaseRiskInputResult.Success) return@withLock false
            transactions.write { sql ->
                currentCoroutineContext().ensureActive()
                val fresh=try { RiskInputSourceStamp(sql).capture(ticket.vineyard,ticket.block,ticket.disease,ticket.type,ticket.start,ticket.end) }
                catch(cancelled:kotlinx.coroutines.CancellationException) { throw cancelled }
                catch(_:IllegalStateException) { return@write false }
                if(fresh!=ticket.stamp) return@write false
                writer.write(sql,evaluation);currentCoroutineContext().ensureActive();true
            }
        }
    }
    private companion object {
        fun copyInput(value:DiseaseRiskInputResult?):DiseaseRiskInputResult? = if(value is DiseaseRiskInputResult.Success)
            DiseaseRiskInputResult.Success(value.input.copy(hourlyWeather=value.input.hourlyWeather.map { it.copy() },
                dailyWeather=value.input.dailyWeather.map { it.copy() },hostContext=value.input.hostContext.copy(
                    observedSymptoms=value.input.hostContext.observedSymptoms.map { it.copy() }))) else value
    }
}

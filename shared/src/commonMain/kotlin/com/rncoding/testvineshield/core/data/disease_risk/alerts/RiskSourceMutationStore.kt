package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Trusted application selection, not imported SQL or an authorization credential. */
internal data class RiskSourceMutationScope(val vineyardId:Long,val blockId:Long,val diseaseId:Long,val modelType:DiseaseRiskModelType,
    val weatherStart:Long?=null,val weatherEnd:Long?=null) {
 init {require(vineyardId>0 && blockId>0 && diseaseId>0);require((weatherStart==null)==(weatherEnd==null));if(weatherStart!=null)require(weatherStart>=0 && weatherEnd!!>weatherStart)}
}
internal enum class RiskSourceMutationKind(val reason:RiskAlertInvalidationReason) {
 CONFIGURATION(RiskAlertInvalidationReason.CONFIGURATION_CHANGED),
 CONTEXT(RiskAlertInvalidationReason.EVIDENCE_REVISED),
 HOST_EVIDENCE(RiskAlertInvalidationReason.EVIDENCE_REVISED),
 WEATHER(RiskAlertInvalidationReason.WEATHER_REPLACED)
}
internal data class RiskSourceMutationOutcome(val changedScopes:Int,val invalidatedStreams:Int,val invalidatedAttempts:Long)

/** Internal transaction kernel. Caller supplies ONE existing immediate writer and original-session guard.
 * No transaction, dispatcher, session acquisition, model execution or live repository registration here.
 * Caller must enumerate every affected scope; parent deletion/ownership transfer requires a separate protocol.
 */
internal object RiskSourceMutationStore {
 suspend fun mutate(sql:RiskAlertJournalSql,owner:Long,actor:Long,requestedScopes:List<RiskSourceMutationScope>,kind:RiskSourceMutationKind,
    actedAt:Long,mutation:suspend(RiskAlertJournalSql)->Unit):RiskSourceMutationOutcome {
  require(requestedScopes.size in 1..128)
  val scopes=requestedScopes.toList()
  require(owner>0 && actor==owner && actedAt>=0)
  require(scopes.map {listOf(it.vineyardId,it.blockId,it.diseaseId,it.modelType)}.toSet().size==scopes.size)
  if(kind==RiskSourceMutationKind.WEATHER)require(scopes.all {it.weatherStart!=null})
  val context=currentCoroutineContext();context.ensureActive()
  suspend fun owned(scope:RiskSourceMutationScope) {
   sql.statement("""SELECT 1 FROM vineyard v JOIN block b ON b.vineyard_id=v.vineyard_id JOIN disease d ON d.disease_id=?4
    WHERE v.user_id=?1 AND v.vineyard_id=?2 AND b.block_id=?3 AND (d.is_predefined=1 OR d.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id=?1))""") {s ->
    s.bindJournal(arrayOf<Any?>(owner,scope.vineyardId,scope.blockId,scope.diseaseId));check(s.step() && !s.step()) {"Source mutation scope is unavailable."}
   }
  }
  var sourceBytes=0L
  suspend fun stamp(scope:RiskSourceMutationScope):String {
   context.ensureActive();owned(scope)
   return RiskInputSourceStamp(sql).capture(scope.vineyardId,scope.blockId,scope.diseaseId,scope.modelType,scope.weatherStart,scope.weatherEnd).also {
    sourceBytes+=it.encodeToByteArray(throwOnInvalidSequence=true).size;check(sourceBytes<=8_388_608) {"Source mutation observation budget exceeded."}
   }
  }
  val before=scopes.map {stamp(it)}
  var streamBytes=0L
  val streams=scopes.map {scope ->RiskInputGapStore.observe(sql,owner,scope.vineyardId,scope.blockId,scope.diseaseId,scope.modelType).also {rows ->
   streamBytes+=rows.sumOf {it.body.encodeToByteArray(throwOnInvalidSequence=true).size.toLong()+it.scope.canonicalKey.encodeToByteArray(throwOnInvalidSequence=true).size};check(streamBytes<=8_388_608) {"Source mutation stream budget exceeded."}
  }}
  check(streams.sumOf {it.size}<=256) {"Too many streams in one source transaction."}
  context.ensureActive();mutation(sql);context.ensureActive()
  val after=scopes.map {stamp(it)}
  // The trusted callback edits sources only, never journal cursors or pending outcomes.
  for((i,scope) in scopes.withIndex())check(RiskInputGapStore.observe(sql,owner,scope.vineyardId,scope.blockId,scope.diseaseId,scope.modelType)==streams[i])
  val database=object:RiskAlertJournalDatabase {override suspend fun <T> transaction(block:suspend RiskAlertJournalSql.()->T):T=block(sql)}
  val journal=RiskAlertJournalStore(database,{resourceOwner,recordActor ->resourceOwner==owner && recordActor==actor})
  var changed=0;var invalidated=0;var pending=0L
  for((i,scope) in scopes.withIndex()) {
   if(before[i]==after[i])continue
   changed++;context.ensureActive()
   val args=arrayOf<Any?>(owner,scope.vineyardId,scope.blockId,scope.diseaseId,scope.modelType.name,actedAt)
   val where="owner_id=?1 AND vineyard_id=?2 AND block_id=?3 AND disease_id=?4 AND model_type=?5 AND revision=1 AND outcome='CAPTURED'"
   val count=sql.statement("SELECT count(*),COALESCE(sum(CASE WHEN captured_at>?6 OR calculated_at>?6 THEN 1 ELSE 0 END),0) FROM risk_alert_attempt WHERE $where") {s ->
    s.bindJournal(args);check(s.step() && s.getLong(1)==0L) {"Mutation clock precedes pending capture."};s.getLong(0)
   }
   pending+=count;check(pending<=1024) {"Too many pending attempts in one source transaction."}
   for(stream in streams[i]) {
    context.ensureActive()
    check(RiskAlertJournalCodec.decodeState(stream.body).latest.evidence.result.calculatedAt<=actedAt)
    sql.statement("SELECT max(acted_at) FROM risk_alert_audit WHERE stream_key=?1") {s ->s.bindText(1,stream.scope.canonicalKey);check(s.step());check(s.isNull(0) || s.getLong(0)<=actedAt) {"Mutation clock precedes journal history."}}
    val result=journal.invalidate(stream.scope,stream.revision,kind.reason,actor,actedAt) {}
    check(result.outcome==JournalOutcome.APPLIED);invalidated++
   }
   sql.execute("UPDATE risk_alert_attempt SET revision=2,outcome='INVALIDATED',finished_at=?6,evaluation_id=NULL WHERE $where",*args)
   context.ensureActive();owned(scope)
  }
  return RiskSourceMutationOutcome(changed,invalidated,pending)
 }
}

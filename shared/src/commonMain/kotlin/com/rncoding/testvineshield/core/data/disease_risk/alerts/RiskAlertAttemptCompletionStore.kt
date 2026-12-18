package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.data.disease_risk.DiseaseRiskStateCodec
import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal abstract class RiskAttemptCompletionTicket internal constructor()
internal enum class AttemptCompletionOutcome { COMMITTED, DUPLICATE, INVALIDATED, REJECTED }
/** No live production caller yet. Caller MUST hold its original session guard BEFORE every transaction.
 * Actor/time, registered model and source input must come from trusted application capture, never import history.
 * Database MUST provide an immediate writer and rollback every Throwable; model calculation stays outside it. */
internal class RiskAlertAttemptCompletionStore(
 private val database:RiskAlertJournalDatabase,
 private val isAuthorized:suspend(Long,Long)->Boolean,
 sha256:RiskAlertSha256,
 codec:DiseaseRiskStateCodec
) {
 private val issuer=Any();private val attempts=RiskAlertAttemptStore()
 private val identities=RiskAttemptIdentityFactory(sha256);private val writer=RiskEvaluationSqlWriter(codec)
 private class Ticket(val issuer:Any,val row:List<String?>,
  val identity:RiskAttemptIdentity,val previousRevision:Long?,val previousKey:String?):RiskAttemptCompletionTicket() {
  val mutex=Mutex();var consumed=false
 }
 /** Return only after the capture transaction COMMIT succeeds. A duplicate capture never issues a new ticket. */
 suspend fun capture(sourceRow:List<String?>,actorId:Long):RiskAttemptCompletionTicket? {
  val row=sourceRow.toList();RiskAttemptHistoryCodec.encode(row);require(row[1]!!.toLong()==actorId)
  return database.transaction {
   authorize(row,actorId)
   val identity=identities.create(row,generation(this,row[2]!!.toLong()))
   val journal=journal(this);val previous=journal.load(identity.scope,actorId)
   if(attempts.capture(this,row)!=AttemptCaptureOutcome.INSERTED)return@transaction null
   currentCoroutineContext().ensureActive();authorize(row,actorId)
   Ticket(issuer,row,identity,previous?.revision,previous?.value?.latest?.canonicalKey)
  }
 }
 suspend fun complete(snapshot:RiskAttemptCompletionTicket,evaluation:DiseaseRiskModelEvaluation,actorId:Long,finishedAt:Long):AttemptCompletionOutcome {
  val ticket=snapshot as? Ticket ?:return AttemptCompletionOutcome.REJECTED
  if(ticket.issuer!==issuer)return AttemptCompletionOutcome.REJECTED
  return ticket.mutex.withLock {
   if(ticket.consumed)return@withLock AttemptCompletionOutcome.REJECTED
   // An uncertain COMMIT cannot be retried through this token. Inspect durable history with fresh authority.
   ticket.consumed=true
   val row=ticket.row;require(actorId==row[1]!!.toLong() && finishedAt>=row[9]!!.toLong())
   val result=evaluation.result
   require(result.vineyardId==row[2]!!.toLong() && result.blockId==row[3]!!.toLong() && result.diseaseId==row[4]!!.toLong() &&
    result.modelType.name==row[5] && result.modelVersion==row[6] && result.calculatedAt==row[10]!!.toLong())
   // Detach mutable result factors before the first suspension.
   val copied=evaluation.copy(result=result.copy(factors=result.factors.map {it.copy()}))
   val evidence=RiskAlertEvidence.capture(ticket.identity.scope,RiskAlertWindow(row[11]!!.toLong(),row[12]!!.toLong()),ticket.identity.fingerprint,copied.result)
   val assessment=RiskAlertPolicy.assess(evidence,monitoringEnabled=true,automaticAlertsEnabled=true)
   database.transaction {
    authorize(row,actorId)
    val stored=attempts.read(this,row[0]!!)
    if(stored!=row)return@transaction AttemptCompletionOutcome.REJECTED
    val current=try {attempts.isCurrent(this,row)}
     catch(cancelled:kotlinx.coroutines.CancellationException) {throw cancelled}
     catch(_:IllegalStateException) {false}
    if(!current) {finish(this,row,"INVALIDATED",finishedAt,null);authorize(row,actorId);return@transaction AttemptCompletionOutcome.INVALIDATED}
    // Bound byte equality complements the SHA storage identity, including in injected collision tests.
    val rebuilt=identities.create(row,generation(this,row[2]!!.toLong()))
    check(rebuilt==ticket.identity)
    var evaluationId:Long?=null
    val outcome=journal(this).commit(assessment,ticket.previousRevision,ticket.previousKey,actorId,finishedAt,ticket.identity.body,
     validateCapturedInputs={sql ->attempts.isCurrent(sql,row)},writeEvaluationAndState={sql ->writer.write(sql,copied).also {evaluationId=it}})
    when(outcome.outcome) {
     JournalOutcome.APPLIED -> {finish(this,row,"COMMITTED",finishedAt,checkNotNull(evaluationId));authorize(row,actorId);AttemptCompletionOutcome.COMMITTED}
     JournalOutcome.DUPLICATE -> {
      val id=statement("SELECT evaluation_id FROM risk_alert_receipt WHERE stream_key=?1 AND assessment_key=?2") {s ->
       s.bindJournal(arrayOf(ticket.identity.scope.canonicalKey,assessment.canonicalKey));check(s.step() && !s.isNull(0));s.getLong(0).also {check(it>0 && !s.step())}
      }
      finish(this,row,"COMMITTED",finishedAt,id);authorize(row,actorId);AttemptCompletionOutcome.DUPLICATE
     }
     JournalOutcome.STALE_SNAPSHOT,JournalOutcome.NO_CHANGE -> {finish(this,row,"INVALIDATED",finishedAt,null);authorize(row,actorId);AttemptCompletionOutcome.INVALIDATED}
    }
   }
  }
 }
 private fun journal(sql:RiskAlertJournalSql)=RiskAlertJournalStore(object:RiskAlertJournalDatabase {
  override suspend fun <T> transaction(block:suspend RiskAlertJournalSql.()->T):T=block(sql)
 },isAuthorized)
 private suspend fun RiskAlertJournalSql.authorize(row:List<String?>,actorId:Long) {
  currentCoroutineContext().ensureActive();check(actorId==row[1]!!.toLong() && isAuthorized(row[1]!!.toLong(),actorId))
  // Scope ownership is also checked by the consent store before duplicate/fresh completion decisions.
  val input=RiskCapturedInputCodec.decode(row[13]!!)
  RiskAlertConsentStore().read(this,RiskAlertConsentScope(actorId,input.vineyardId,input.blockId,input.diseaseId,
   DiseaseRiskModelType.valueOf(row[5]!!),row[6]!!,requireNotNull(input.monitoringStartDate)),actorId)
 }
 private suspend fun generation(sql:RiskAlertJournalSql,vineyard:Long):String=sql.statement(
  "SELECT length(CAST(generation AS BLOB)),CAST(generation AS BLOB) FROM weather_source WHERE vineyard_id=?1") {s ->
  s.bindLong(1,vineyard);check(s.step() && s.getColumnType(0)==1 && s.getLong(0) in 1..128 && s.getColumnType(1)==4)
  s.getBlob(1).decodeToString(throwOnInvalidSequence=true).also {check(it.isNotBlank() && !s.step())}
 }
 private suspend fun finish(sql:RiskAlertJournalSql,row:List<String?>,outcome:String,at:Long,evaluation:Long?) {
  currentCoroutineContext().ensureActive()
  sql.execute("UPDATE risk_alert_attempt SET revision=2,outcome=?1,finished_at=?2,evaluation_id=?3 WHERE capture_key=?4 AND revision=1 AND outcome='CAPTURED'",outcome,at,evaluation,row[0])
  check(sql.changed()==1L);currentCoroutineContext().ensureActive()
 }
}

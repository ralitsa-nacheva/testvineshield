package com.rncoding.testvineshield.core.data.disease_risk.alerts
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
internal data class InertAttemptHistoryCapsule(val origin:RiskAttemptHistoryOrigin,val body:String)
/** Same confined reader as portable graph. Only current owned scope; origin IDs remain inside inert body. */
internal suspend fun captureRiskAttemptHistory(sql:RiskAlertJournalSql,ownerId:Long,maxRows:Int,maxBytes:Long):List<InertAttemptHistoryCapsule> {
 require(ownerId>0 && maxRows in 0..100_000 && maxBytes>=0)
 val context=currentCoroutineContext();var bytes=0L
 val where="""owner_id=?1 AND vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id=?1)
 AND block_id IN (SELECT block_id FROM block WHERE block.vineyard_id=risk_alert_attempt.vineyard_id)
 AND disease_id IN (SELECT disease_id FROM disease WHERE is_predefined=1 OR workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id=?1))"""
 return sql.statement(RiskAlertAttemptStore.select(where,"capture_key COLLATE BINARY",maxRows+1)) {s ->
  s.bindLong(1,ownerId);buildList {
   while(s.step()) {
    context.ensureActive();check(size<maxRows)
    val row=RiskAlertAttemptStore.row(s,maxBytes-bytes);val body=RiskAttemptHistoryCodec.encode(row)
    val origin=RiskAttemptHistoryCodec.validate(body)
    bytes+=body.encodeToByteArray(throwOnInvalidSequence=true).size+origin.key.encodeToByteArray(throwOnInvalidSequence=true).size;check(bytes<=maxBytes)
    add(InertAttemptHistoryCapsule(origin,body))
   }
  }
 }
}

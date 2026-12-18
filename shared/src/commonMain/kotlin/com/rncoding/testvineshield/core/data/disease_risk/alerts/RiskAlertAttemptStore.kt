package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertConsentScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class AttemptCaptureOutcome { INSERTED, DUPLICATE, STALE }
/** Caller must retain original SessionManager guard before its immediate transaction. No model executes here.
 * DUPLICATE reports stored history only; it is never permission to resume/replay an attempt. */
internal class RiskAlertAttemptStore {
 suspend fun capture(sql:RiskAlertJournalSql,sourceRow:List<String?>):AttemptCaptureOutcome {
  require(sourceRow.size==21)
  val row=sourceRow.toList() // Retain a private capture across suspending SQL callbacks.
  val body=RiskAttemptHistoryCodec.encode(row);require(row[17]=="1" && row[18]=="CAPTURED")
  val input=RiskCapturedInputCodec.decode(requireNotNull(row[13]))
  val type=DiseaseRiskModelType.valueOf(row[5]!!);val owner=row[1]!!.toLong()
  val scope=RiskAlertConsentScope(owner,input.vineyardId,input.blockId,input.diseaseId,type,row[6]!!,requireNotNull(input.monitoringStartDate))
  RiskAlertConsentStore().read(sql,scope,owner) // Exact owned scope, even for a duplicate lookup.
  val existing=read(sql,row[0]!!)
  if(existing!=null) {check(existing.take(17)==row.take(17)) {"Attempt capture key/body conflict"};return AttemptCaptureOutcome.DUPLICATE}
  if(!isCurrent(sql,row))return AttemptCaptureOutcome.STALE
  currentCoroutineContext().ensureActive()
  val values: List<Any?> = row.mapIndexed {i,v ->if(v==null)null else if(i in RiskAttemptHistoryCodec.numeric)v.toLong() else v}
  sql.execute("INSERT INTO risk_alert_attempt(${RiskAlertAttemptSchema.columns.joinToString(",")}) VALUES(${row.indices.joinToString(","){"?${it+1}"}})",*values.toTypedArray())
  check(RiskAttemptHistoryCodec.validate(body).ownerId==owner)
  currentCoroutineContext().ensureActive();return AttemptCaptureOutcome.INSERTED
 }
 /** Rechecks live consent/source/state on the SAME immediate writer, before any completion writes. */
 internal suspend fun isCurrent(sql:RiskAlertJournalSql,row:List<String?>):Boolean {
  val input=RiskCapturedInputCodec.decode(requireNotNull(row[13]))
  val type=DiseaseRiskModelType.valueOf(row[5]!!);val owner=row[1]!!.toLong()
  val scope=RiskAlertConsentScope(owner,input.vineyardId,input.blockId,input.diseaseId,type,row[6]!!,requireNotNull(input.monitoringStartDate))
  val consent=RiskAlertConsentStore().read(sql,scope,owner)
  if(!consent.effective || consent.revision!=row[8]!!.toLong() || row[7]!=RiskAlertConsentPolicy.VERSION)return false
  val source=RiskInputSourceStamp(sql).capture(input.vineyardId,input.blockId,input.diseaseId,type,row[11]!!.toLong(),row[12]!!.toLong())
  if(source!=row[14])return false
  val state=sql.statement("SELECT model_version,state_type,state_payload FROM disease_risk_model_state WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND model_type=?4") {s ->
   s.bindJournal(arrayOf<Any?>(input.vineyardId,input.blockId,input.diseaseId,type.name))
   if(!s.step())null else listOf(s.getText(0),s.getText(1),s.getText(2)).also {check(!s.step())}
  }
  if(state==null) {if(row[15]!=null || row[16]!=null)return false}
  else if(state[0]!=row[6] || state[1]!=row[15] || state[2]!=row[16])return false
  return true
 }
 internal suspend fun read(sql:RiskAlertJournalSql,key:String):List<String?>? = sql.statement(select("capture_key=?1","capture_key",1)) {s ->
  s.bindText(1,key);if(!s.step())null else row(s).also {check(!s.step())}
 }
 companion object {
  fun select(where:String,order:String,limit:Int):String {
   val c=RiskAlertAttemptSchema.columns
   return "SELECT "+(c+c.map {"length(CAST($it AS BLOB))"}+c.map {"CAST($it AS BLOB)"}).joinToString(",")+" FROM risk_alert_attempt WHERE $where ORDER BY $order LIMIT $limit"
  }
  fun row(s:androidx.sqlite.SQLiteStatement,maxBytes:Long=RiskAttemptHistoryCodec.MAX_BYTES.toLong()):List<String?> {
   var bytes=0L
   val r=List(21) {i ->if(s.isNull(i)){check(i in RiskAttemptHistoryCodec.nullable);null}else {
    check(s.getColumnType(i)==if(i in RiskAttemptHistoryCodec.numeric)1 else 3)
    val size=s.getLong(21+i);val maximum=if(i in setOf(13,14,16))1_048_576L else 128L;check(size in 0..maximum);bytes+=size;check(bytes<=minOf(RiskAttemptHistoryCodec.MAX_BYTES.toLong(),maxBytes))
    s.getBlob(42+i).decodeToString(throwOnInvalidSequence=true)
   }}
   RiskAttemptHistoryCodec.encode(r);return r
  }
 }
}

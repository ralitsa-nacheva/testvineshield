package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
/** Same original-session guarded immediate writer as gap protection. No independent commit or execution. */
internal object RiskInputFailureStore {
 fun kind(loaded:DiseaseRiskPersistence.StateLoadResult,input:DiseaseRiskInputResult?):RiskInputFailureKind?=when(loaded) {
  is DiseaseRiskPersistence.StateLoadResult.IncompatibleVersion ->RiskInputFailureKind.STATE_INCOMPATIBLE
  is DiseaseRiskPersistence.StateLoadResult.InvalidState ->RiskInputFailureKind.STATE_INVALID
  else ->when(input) {
   null,is DiseaseRiskInputResult.Success,DiseaseRiskInputResult.NoNewWeather ->null
   is DiseaseRiskInputResult.InsufficientWeather ->RiskInputFailureKind.WEATHER_UNAVAILABLE
   DiseaseRiskInputResult.InsufficientStageEvidence ->RiskInputFailureKind.STAGE_UNAVAILABLE
   DiseaseRiskInputResult.SoilWetnessEvidenceUnavailable ->RiskInputFailureKind.SOIL_UNAVAILABLE
   is DiseaseRiskInputResult.MissingMonitoringConfiguration ->RiskInputFailureKind.CONFIGURATION_MISSING
   is DiseaseRiskInputResult.MonitoringDisabled ->RiskInputFailureKind.MONITORING_DISABLED
   is DiseaseRiskInputResult.MissingVineyard ->RiskInputFailureKind.VINEYARD_UNAVAILABLE
   is DiseaseRiskInputResult.InvalidTimeZone ->RiskInputFailureKind.TIME_ZONE_INVALID
   is DiseaseRiskInputResult.Failure ->RiskInputFailureKind.INPUT_FAILURE
  }
 }
 suspend fun insert(sql:RiskAlertJournalSql,source:List<String?>):Boolean {
  val row=source.toList();RiskInputFailureHistoryCodec.encode(row)
  sql.statement("""SELECT 1 FROM vineyard v JOIN block b ON b.vineyard_id=v.vineyard_id JOIN disease d ON d.disease_id=?4
   WHERE v.user_id=?1 AND v.vineyard_id=?2 AND b.block_id=?3 AND (d.is_predefined=1 OR d.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id=?1))""") {s ->
   s.bindJournal(arrayOf<Any?>(row[1]!!.toLong(),row[2]!!.toLong(),row[3]!!.toLong(),row[4]!!.toLong()));check(s.step() && !s.step()) {"Failure scope is unavailable."}
  }
  val old=sql.statement(select("failure_key=?1",1)) {s ->s.bindText(1,row[0]!!);if(!s.step())null else read(s).also {check(!s.step())}}
  if(old!=null) {check(old==row) {"Failure key/body conflict"};return false}
  val values:List<Any?> =row.mapIndexed {i,v ->if(v==null)null else if(i in RiskInputFailureHistoryCodec.numeric)v.toLong() else v}
  currentCoroutineContext().ensureActive()
  sql.execute("INSERT INTO risk_input_failure(${RiskInputFailureSchema.columns.joinToString(",")}) VALUES(${row.indices.joinToString(","){"?${it+1}"}})",*values.toTypedArray())
  currentCoroutineContext().ensureActive();return true
 }
 fun select(where:String,limit:Int):String {
  val c=RiskInputFailureSchema.columns
  return "SELECT "+(c+c.map {"length(CAST($it AS BLOB))"}+c.map {"CAST($it AS BLOB)"}).joinToString(",")+" FROM risk_input_failure WHERE $where ORDER BY failure_key COLLATE BINARY LIMIT $limit"
 }
 fun read(s:androidx.sqlite.SQLiteStatement,remaining:Long=4194304):List<String?> {
  var bytes=0L
  val row=List(18) {i ->if(s.isNull(i)){check(i in RiskInputFailureHistoryCodec.nullable);null}else {
   check(s.getColumnType(i)==if(i in RiskInputFailureHistoryCodec.numeric)1 else 3)
   val size=s.getLong(18+i);check(size in 0..if(i in setOf(13,15))1_048_576L else 128L);bytes+=size;check(bytes<=minOf(4194304L,remaining))
   s.getBlob(36+i).decodeToString(throwOnInvalidSequence=true)
  }}
  RiskInputFailureHistoryCodec.encode(row);return row
 }
}
internal data class InertInputFailureCapsule(val origin:RiskInputFailureHistoryOrigin,val body:String)
internal suspend fun captureRiskInputFailureHistory(sql:RiskAlertJournalSql,owner:Long,maxRows:Int,maxBytes:Long):List<InertInputFailureCapsule> {
 require(owner>0 && maxRows in 0..100000 && maxBytes>=0)
 val context=currentCoroutineContext();var bytes=0L
 val where="""owner_id=?1 AND vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id=?1)
 AND block_id IN (SELECT block_id FROM block WHERE block.vineyard_id=risk_input_failure.vineyard_id)
 AND disease_id IN (SELECT disease_id FROM disease WHERE is_predefined=1 OR workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id=?1))"""
 return sql.statement(RiskInputFailureStore.select(where,maxRows+1)) {s ->s.bindLong(1,owner);buildList {
  while(s.step()) {
   context.ensureActive();check(size<maxRows);val row=RiskInputFailureStore.read(s,maxBytes-bytes)
   val body=RiskInputFailureHistoryCodec.encode(row);val origin=RiskInputFailureHistoryCodec.validate(body)
   bytes+=body.encodeToByteArray(throwOnInvalidSequence=true).size+origin.key.encodeToByteArray(throwOnInvalidSequence=true).size;check(bytes<=maxBytes)
   add(InertInputFailureCapsule(origin,body))
  }
 }}
}

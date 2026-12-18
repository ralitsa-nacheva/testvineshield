package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class ObservedRiskGapStream(val scope:RiskAlertScope,val revision:Long,val body:String)
/** Same confined reader/writer, original session guard outside. No result or requested window is fabricated. */
internal object RiskInputGapStore {
 fun reason(loaded:DiseaseRiskPersistence.StateLoadResult,input:DiseaseRiskInputResult?):RiskAlertInvalidationReason?=when(loaded) {
  is DiseaseRiskPersistence.StateLoadResult.IncompatibleVersion ->RiskAlertInvalidationReason.MODEL_CHANGED
  is DiseaseRiskPersistence.StateLoadResult.InvalidState ->RiskAlertInvalidationReason.COVERAGE_GAP
  else ->when(input) {
   null,is DiseaseRiskInputResult.Success,DiseaseRiskInputResult.NoNewWeather ->null
   is DiseaseRiskInputResult.MonitoringDisabled,is DiseaseRiskInputResult.MissingMonitoringConfiguration ->RiskAlertInvalidationReason.CONFIGURATION_CHANGED
   else ->RiskAlertInvalidationReason.COVERAGE_GAP
  }
 }
 suspend fun observe(sql:RiskAlertJournalSql,owner:Long,vineyard:Long,block:Long,disease:Long,type:DiseaseRiskModelType):List<ObservedRiskGapStream> {
  val context=currentCoroutineContext()
  return sql.statement("""SELECT length(CAST(stream_key AS BLOB)),CAST(stream_key AS BLOB),revision,length(CAST(payload AS BLOB)),CAST(payload AS BLOB),typeof(stream_key),typeof(payload)
   FROM risk_alert_stream WHERE owner_id=?1 AND vineyard_id=?2 AND block_id=?3 AND disease_id=?4
   ORDER BY stream_key COLLATE BINARY LIMIT 257""") {s ->
   s.bindJournal(arrayOf<Any?>(owner,vineyard,block,disease));buildList {
    var count=0;var bytes=0L
    while(s.step()) {
     context.ensureActive();check(++count<=256);check(s.getColumnType(0)==1 && s.getColumnType(1)==4 && s.getColumnType(2)==1 && s.getColumnType(3)==1 && s.getColumnType(4)==4 && s.getText(5)=="text" && s.getText(6)=="text")
     val keySize=s.getLong(0);check(keySize in 1..4096)
     val size=s.getLong(3);check(size in 1..524288);bytes+=size+keySize;check(bytes<=4_194_304)
     val body=s.getBlob(4).decodeToString(throwOnInvalidSequence=true);val state=RiskAlertJournalCodec.decodeState(body);val scope=state.scope
     check(scope.ownerId==owner && scope.vineyardId==vineyard && scope.blockId==block && scope.diseaseId==disease && scope.canonicalKey==s.getBlob(1).decodeToString(throwOnInvalidSequence=true))
     check(s.getLong(2)>0)
     if(scope.modelType==type)add(ObservedRiskGapStream(scope,s.getLong(2),body))
    }
   }
  }
 }
 suspend fun apply(sql:RiskAlertJournalSql,owner:Long,vineyard:Long,block:Long,disease:Long,type:DiseaseRiskModelType,
  calculatedAt:Long,actedAt:Long,reason:RiskAlertInvalidationReason,observed:List<ObservedRiskGapStream>):Boolean {
  require(actedAt>=calculatedAt && calculatedAt>=0)
  if(observe(sql,owner,vineyard,block,disease,type)!=observed)return false
  val where="owner_id=?1 AND vineyard_id=?2 AND block_id=?3 AND disease_id=?4 AND model_type=?5 AND revision=1 AND outcome='CAPTURED' AND calculated_at<=?6"
  val args=arrayOf<Any?>(owner,vineyard,block,disease,type.name,calculatedAt,actedAt)
  sql.statement("SELECT count(*),COALESCE(sum(CASE WHEN captured_at>?7 THEN 1 ELSE 0 END),0) FROM risk_alert_attempt WHERE $where") {s ->
   s.bindJournal(args);check(s.step() && s.getLong(0) in 0..1024) {"Too many pending attempts for one gap transaction."}
   check(s.getLong(1)==0L) {"Gap clock precedes pending capture."}
  }
  val database=object:RiskAlertJournalDatabase {override suspend fun <T> transaction(block:suspend RiskAlertJournalSql.()->T):T=block(sql)}
  val journal=RiskAlertJournalStore(database,{resourceOwner,actor ->resourceOwner==owner && actor==owner})
  for(stream in observed) {
   currentCoroutineContext().ensureActive()
   val latest=RiskAlertJournalCodec.decodeState(stream.body).latest.evidence
   if(latest.window.endExclusive>calculatedAt)continue // Historical requests cannot revoke a newer assessment.
   val outcome=journal.recordInputGap(stream.scope,stream.revision,reason,owner,actedAt)
   check(outcome.outcome==JournalOutcome.APPLIED || outcome.outcome==JournalOutcome.NO_CHANGE)
  }
  currentCoroutineContext().ensureActive()
  sql.execute("UPDATE risk_alert_attempt SET revision=2,outcome='INVALIDATED',finished_at=?7,evaluation_id=NULL WHERE $where",*args)
  currentCoroutineContext().ensureActive();return true
 }
}

package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Transient candidate selection, never an authorization credential or a persisted/imported command. */
internal data class RiskContextMutationPlan(val scopes:List<RiskSourceMutationScope>,val selectedStreams:Int,val pendingAttempts:Long)

/** Read-only vineyard/block context selection. The eventual caller must retain its ORIGINAL session
 * guard and ONE immediate writer through selection, source edit and invalidation. An empty plan still
 * requires an owned source edit; no plan authorizes deletion, ownership transfer or child reparenting.
 * Production vineyard updates bind this selection through RiskVineyardContextWriter; other parent
 * mutation protocols must retain the same guard/writer requirement.
 */
internal object RiskContextMutationPlanner {
 suspend fun select(sql:RiskAlertJournalSql,owner:Long,vineyard:Long,block:Long?=null,disease:Long?=null):RiskContextMutationPlan {
  require(owner>0 && vineyard>0 && (block==null || block>0) && (disease==null || disease>0))
  val context=currentCoroutineContext();context.ensureActive()
  val args=arrayOf<Any?>(vineyard,owner,block,disease)
  sql.statement("SELECT user_id FROM vineyard WHERE vineyard_id=?1") {s ->
   s.bindLong(1,vineyard);check(s.step() && s.getColumnType(0)==1 && s.getLong(0)==owner && !s.step()) {"Context vineyard is unavailable."}
  }
  if(block!=null)sql.statement("SELECT vineyard_id FROM block WHERE block_id=?1") {s ->
   s.bindLong(1,block);check(s.step() && s.getColumnType(0)==1 && s.getLong(0)==vineyard && !s.step()) {"Context block is unavailable."}
  }
  // Refuse inconsistent owner metadata rather than silently skipping potentially affected history.
  for(table in listOf("risk_alert_stream","risk_alert_attempt","risk_alert_consent"))sql.statement("SELECT 1 FROM $table WHERE vineyard_id=?1 AND (?3 IS NULL OR block_id=?3) AND (?4 IS NULL OR disease_id=?4) AND (typeof(owner_id)!='integer' OR owner_id!=?2) LIMIT 1") {s ->
   s.bindJournal(args);check(!s.step()) {"Context history owner is inconsistent."}
  }
  val pending=sql.statement("SELECT count(*) FROM risk_alert_attempt WHERE vineyard_id=?1 AND owner_id=?2 AND (?3 IS NULL OR block_id=?3) AND (?4 IS NULL OR disease_id=?4) AND revision=1 AND outcome='CAPTURED'") {s ->
   s.bindJournal(args);check(s.step());s.getLong(0).also {check(it in 0..1024) {"Too many pending context attempts."}}
  }
  val scopes=sql.statement("""SELECT block_id,disease_id,typeof(model_type),length(CAST(model_type AS BLOB)),CAST(model_type AS BLOB) FROM (
   SELECT block_id,disease_id,model_type FROM disease_risk_monitoring_configuration WHERE vineyard_id=?1 AND (?3 IS NULL OR block_id=?3) AND (?4 IS NULL OR disease_id=?4)
   UNION SELECT block_id,disease_id,model_type FROM disease_risk_model_state WHERE vineyard_id=?1 AND (?3 IS NULL OR block_id=?3) AND (?4 IS NULL OR disease_id=?4)
   UNION SELECT block_id,disease_id,model_type FROM risk_alert_consent WHERE vineyard_id=?1 AND owner_id=?2 AND (?3 IS NULL OR block_id=?3) AND (?4 IS NULL OR disease_id=?4)
   UNION SELECT block_id,disease_id,model_type FROM risk_alert_attempt WHERE vineyard_id=?1 AND owner_id=?2 AND (?3 IS NULL OR block_id=?3) AND (?4 IS NULL OR disease_id=?4) AND revision=1 AND outcome='CAPTURED'
   ) ORDER BY block_id,disease_id,model_type COLLATE BINARY LIMIT 129""") {s ->
   s.bindJournal(args);buildSet {
    while(s.step()) {
     context.ensureActive();check(size<128) {"Too many context impact scopes."}
     check(s.getColumnType(0)==1 && s.getColumnType(1)==1 && s.getText(2)=="text" && s.getLong(3) in 1..128)
     val name=s.getBlob(4).decodeToString(throwOnInvalidSequence=true)
     add(RiskSourceMutationScope(vineyard,s.getLong(0),s.getLong(1),DiseaseRiskModelType.valueOf(name)))
    }
   }
  }.toMutableSet()
  var streams=0;var bytes=0L
  sql.statement("""SELECT block_id,disease_id,typeof(stream_key),typeof(payload),length(CAST(stream_key AS BLOB)),length(CAST(payload AS BLOB)),CAST(stream_key AS BLOB),CAST(payload AS BLOB)
    FROM risk_alert_stream WHERE vineyard_id=?1 AND owner_id=?2 AND (?3 IS NULL OR block_id=?3) AND (?4 IS NULL OR disease_id=?4) ORDER BY stream_key COLLATE BINARY LIMIT 257""") {s ->
   s.bindJournal(args)
   while(s.step()) {
    context.ensureActive();check(++streams<=256) {"Too many context streams."}
    check(s.getColumnType(0)==1 && s.getColumnType(1)==1 && s.getText(2)=="text" && s.getText(3)=="text")
    check(s.getLong(4) in 1..4096 && s.getLong(5) in 1..524288)
    bytes+=s.getLong(4)+s.getLong(5);check(bytes<=8_388_608) {"Context stream observation budget exceeded."}
    val key=s.getBlob(6).decodeToString(throwOnInvalidSequence=true)
    val scope=RiskAlertJournalCodec.decodeState(s.getBlob(7).decodeToString(throwOnInvalidSequence=true)).scope
    check(scope.ownerId==owner && scope.vineyardId==vineyard && scope.blockId==s.getLong(0) && scope.diseaseId==s.getLong(1) && scope.canonicalKey==key)
    scopes.add(RiskSourceMutationScope(vineyard,scope.blockId,scope.diseaseId,scope.modelType));check(scopes.size<=128)
   }
  }
  val ordered=scopes.sortedWith(compareBy<RiskSourceMutationScope> {it.blockId}.thenBy {it.diseaseId}.thenBy {it.modelType.name})
  for(scope in ordered) {
   context.ensureActive()
   sql.statement("""SELECT 1 FROM block b JOIN vineyard v ON v.vineyard_id=b.vineyard_id JOIN disease d ON d.disease_id=?3
    WHERE v.user_id=?1 AND v.vineyard_id=?2 AND b.block_id=?4 AND
    ((d.is_predefined=1 AND d.workspace_id IS NULL) OR (d.is_predefined=0 AND d.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id=?1)))""") {s ->
    s.bindJournal(arrayOf<Any?>(owner,vineyard,scope.diseaseId,scope.blockId));check(s.step() && !s.step()) {"Context impact scope is unavailable."}
   }
  }
  context.ensureActive();return RiskContextMutationPlan(ordered,streams,pending)
 }
}

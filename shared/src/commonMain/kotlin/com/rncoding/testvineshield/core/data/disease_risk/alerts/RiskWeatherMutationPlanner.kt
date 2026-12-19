package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheRequest
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Read-only candidate selection, not proof every candidate is affected, nor authority or permission to delete old evaluations. Never persisted/restored. */
internal data class RiskWeatherMutationPlan(val scopes:List<RiskSourceMutationScope>,val firstSuccess:Boolean,
 val incomingHours:Int,val selectedStart:Long?,val selectedEnd:Long?)

/** Caller retains the original session and same immediate writer through plan + actual completion.
 * NOT bound to the production cache in this checkpoint. Timestamp inputs are the mapped complete hours,
 * not a fabricated model window. Include old streams/pending captures even after config removal.
 */
internal object RiskWeatherMutationPlanner {
 suspend fun select(sql:RiskAlertJournalSql,request:WeatherCacheRequest,owner:Long,timestamps:List<Long>,now:Long):RiskWeatherMutationPlan? {
  require(request.kind=="history" && owner>0 && request.ownerId==owner && request.vineyardId>0)
  require(now>=request.attemptedAt && request.attemptedAt>0)
  require(timestamps.size<=50000)
  val selected=timestamps.toList()
  require(selected.toSet().size==selected.size && selected.all {it>=0 && it<=now-3_600_000L && it<=Long.MAX_VALUE-3_600_000L})
  require(request.latitude.isFinite() && request.latitude in -90.0..90.0 && request.longitude.isFinite() && request.longitude in -180.0..180.0)
  require(request.generation.isNotBlank() && request.generation.encodeToByteArray(throwOnInvalidSequence=true).size<=128)
  require(request.token.isNotBlank() && request.token.encodeToByteArray(throwOnInvalidSequence=true).size<=128)
  require(request.timeZone.isNotBlank() && request.timeZone.encodeToByteArray(throwOnInvalidSequence=true).size<=128)
  val context=currentCoroutineContext();context.ensureActive()
  // Match exactly the existing cache request identity before reading other scopes. No token replacement.
  val current=sql.statement("""SELECT s.succeeded_at FROM vineyard v JOIN weather_source g ON g.vineyard_id=v.vineyard_id
   JOIN weather_cache_status s ON s.vineyard_id=v.vineyard_id AND s.kind='history'
   WHERE v.vineyard_id=?1 AND v.user_id=?2 AND v.latitude=?3 AND v.longitude=?4 AND v.time_zone COLLATE BINARY=?5
   AND g.generation COLLATE BINARY=?6 AND s.generation COLLATE BINARY=?6 AND s.token COLLATE BINARY=?7 AND s.state='started'
   AND s.latitude=?3 AND s.longitude=?4 AND s.time_zone COLLATE BINARY=?5 AND s.attempted_at=?8""") {s ->
   s.bindLong(1,request.vineyardId);s.bindLong(2,owner);s.bindDouble(3,request.latitude);s.bindDouble(4,request.longitude)
   s.bindText(5,request.timeZone);s.bindText(6,request.generation);s.bindText(7,request.token);s.bindLong(8,request.attemptedAt)
   if(!s.step())null else {
    val first=s.isNull(0);if(!first)check(s.getColumnType(0)==1 && s.getLong(0)>=0 && s.getLong(0)<=now)
    first.also {check(!s.step())}
   }
  } ?:return null
  val start=selected.minOrNull();val end=selected.maxOrNull()?.plus(3_600_000L)
  val scopes=sql.statement("""SELECT block_id,disease_id,model_type,length(CAST(model_type AS BLOB)),CAST(model_type AS BLOB) FROM (
   SELECT block_id,disease_id,model_type FROM disease_risk_monitoring_configuration WHERE vineyard_id=?1
   UNION SELECT block_id,disease_id,model_type FROM risk_alert_attempt WHERE vineyard_id=?1 AND owner_id=?2 AND revision=1 AND outcome='CAPTURED'
   ) ORDER BY block_id,disease_id,model_type COLLATE BINARY LIMIT 129""") {s ->
   s.bindJournal(arrayOf<Any?>(request.vineyardId,owner));buildList {
    while(s.step()) {
     context.ensureActive();check(size<128) {"Too many weather impact scopes."}
     check(s.getColumnType(0)==1 && s.getColumnType(1)==1 && s.getColumnType(2)==3)
     check(s.getLong(0)>0 && s.getLong(1)>0)
     // Models are a small fixed enum; bound text before allocating it.
     check(s.getColumnType(3)==1 && s.getLong(3) in 1..128)
     val name=s.getBlob(4).decodeToString(throwOnInvalidSequence=true)
     add(RiskSourceMutationScope(request.vineyardId,s.getLong(0),s.getLong(1),DiseaseRiskModelType.valueOf(name),start,end))
    }
   }
  }
  val combined=scopes.toMutableSet()
  sql.statement("""SELECT block_id,disease_id,length(CAST(stream_key AS BLOB)),CAST(stream_key AS BLOB),length(CAST(payload AS BLOB)),CAST(payload AS BLOB),typeof(stream_key),typeof(payload)
    FROM risk_alert_stream WHERE vineyard_id=?1 AND owner_id=?2 ORDER BY stream_key COLLATE BINARY LIMIT 257""") {s ->
   s.bindJournal(arrayOf<Any?>(request.vineyardId,owner));var count=0;var bytes=0L
   while(s.step()) {
    context.ensureActive();check(++count<=256)
    check(s.getText(6)=="text" && s.getText(7)=="text")
    check(s.getColumnType(0)==1 && s.getColumnType(1)==1 && s.getLong(2) in 1..4096 && s.getLong(4) in 1..524288)
    bytes+=s.getLong(2)+s.getLong(4);check(bytes<=8_388_608)
    val key=s.getBlob(3).decodeToString(throwOnInvalidSequence=true)
    val scope=RiskAlertJournalCodec.decodeState(s.getBlob(5).decodeToString(throwOnInvalidSequence=true)).scope
    check(scope.ownerId==owner && scope.vineyardId==request.vineyardId && scope.blockId==s.getLong(0) && scope.diseaseId==s.getLong(1) && scope.canonicalKey==key)
    combined.add(RiskSourceMutationScope(scope.vineyardId,scope.blockId,scope.diseaseId,scope.modelType,start,end));check(combined.size<=128)
   }
  }
  val ordered=combined.sortedWith(compareBy<RiskSourceMutationScope> {it.blockId}.thenBy {it.diseaseId}.thenBy {it.modelType.name})
  for(scope in ordered) {
   context.ensureActive()
   sql.statement("""SELECT 1 FROM block b JOIN vineyard v ON v.vineyard_id=b.vineyard_id JOIN disease d ON d.disease_id=?3
    WHERE v.user_id=?1 AND v.vineyard_id=?2 AND b.block_id=?4 AND (d.is_predefined=1 OR d.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id=?1))""") {s ->
    s.bindJournal(arrayOf<Any?>(owner,request.vineyardId,scope.diseaseId,scope.blockId));check(s.step() && !s.step()) {"Weather impact scope is unavailable."}
   }
  }
  context.ensureActive();return RiskWeatherMutationPlan(ordered,current,selected.size,start,end)
 }
}

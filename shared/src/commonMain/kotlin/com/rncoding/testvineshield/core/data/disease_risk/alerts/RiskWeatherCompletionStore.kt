package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheRequest
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertInvalidationReason
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class RiskWeatherCompletionOutcome(val inserted:Int,val invalidatedStreams:Int,val invalidatedAttempts:Int)
/** Transaction bridge, not yet repository-bound. Original permit + ONE immediate writer are required.
 * Trusted callback must call completeHistoryPreservingGenerated on that same confined Room connection.
 * No network/session/transaction acquisition here. Candidate plans are re-read inside this writer.
 */
internal object RiskWeatherCompletionStore {
 private data class Window(val start:Long,val end:Long)
 private data class Pending(val key:String,val captured:Long,val calculated:Long,val window:Window)
 suspend fun complete(sql:RiskAlertJournalSql,request:WeatherCacheRequest,owner:Long,timestamps:List<Long>,now:Long,
   completeCache:suspend()->Int?):RiskWeatherCompletionOutcome? {
  val plan=RiskWeatherMutationPlanner.select(sql,request,owner,timestamps,now) ?:return null
  val context=currentCoroutineContext()
  val streams=plan.scopes.map {RiskInputGapStore.observe(sql,owner,it.vineyardId,it.blockId,it.diseaseId,it.modelType)}
  check(streams.sumOf {it.size}<=256)
  check(streams.sumOf {list ->list.sumOf {it.body.encodeToByteArray(throwOnInvalidSequence=true).size.toLong()+it.scope.canonicalKey.encodeToByteArray(throwOnInvalidSequence=true).size}}<=8_388_608)
  var pendingCount=0
  suspend fun pending(scope:RiskSourceMutationScope):List<Pending> = sql.statement("""SELECT length(CAST(capture_key AS BLOB)),CAST(capture_key AS BLOB),captured_at,calculated_at,window_start,window_end,finished_at,evaluation_id,typeof(capture_key)
   FROM risk_alert_attempt WHERE owner_id=?1 AND vineyard_id=?2 AND block_id=?3 AND disease_id=?4 AND model_type=?5 AND revision=1 AND outcome='CAPTURED'
   ORDER BY capture_key COLLATE BINARY LIMIT 1025""") {s ->
   s.bindJournal(arrayOf<Any?>(owner,scope.vineyardId,scope.blockId,scope.diseaseId,scope.modelType.name));buildList {
    while(s.step()) {
     context.ensureActive();check(++pendingCount<=1024);check(s.getText(8)=="text");check(s.getColumnType(0)==1 && s.getLong(0)==36L)
     val key=s.getBlob(1).decodeToString(throwOnInvalidSequence=true);check(key.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")))
     for(i in 2..5)check(s.getColumnType(i)==1)
     val captured=s.getLong(2);val calculated=s.getLong(3);val start=s.getLong(4);val end=s.getLong(5)
     check(start>=0 && end>start && calculated>=end && captured>=calculated && s.isNull(6) && s.isNull(7))
     add(Pending(key,captured,calculated,Window(start,end)))
    }
   }
  }
  val attempts=plan.scopes.map {pending(it)}
  val streamEvidence=streams.map {rows ->rows.map {row ->
   val state=RiskAlertJournalCodec.decodeState(row.body)
   buildList {add(state.latest.evidence);state.episode?.let {episode ->add(episode.firstEvidence);add(episode.supportingEvidence);episode.closedBy?.let {add(it)}}}
  }}
  val windows=plan.scopes.indices.map {i ->(streamEvidence[i].flatten().map {Window(it.window.startInclusive,it.window.endExclusive)}+attempts[i].map {it.window}).toSet()}
  var sourceBytes=0L
  suspend fun capture(scope:RiskSourceMutationScope,window:Window):String {
   context.ensureActive()
   return RiskInputSourceStamp(sql).capture(scope.vineyardId,scope.blockId,scope.diseaseId,scope.modelType,window.start,window.end).also {
    sourceBytes+=it.encodeToByteArray(throwOnInvalidSequence=true).size;check(sourceBytes<=8_388_608)
   }
  }
  val before=plan.scopes.indices.map {i ->windows[i].associateWith {capture(plan.scopes[i],it)}}
  suspend fun linked():List<Long> = sql.statement("""SELECT evaluation_id FROM (
    SELECT r.evaluation_id FROM risk_alert_receipt r JOIN risk_alert_stream s ON s.stream_key=r.stream_key
     WHERE s.owner_id=?1 AND s.vineyard_id=?2 AND r.evaluation_id IS NOT NULL
    UNION SELECT evaluation_id FROM risk_alert_attempt WHERE owner_id=?1 AND vineyard_id=?2 AND evaluation_id IS NOT NULL)
    ORDER BY evaluation_id LIMIT 10001""") {s ->s.bindJournal(arrayOf<Any?>(owner,request.vineyardId));buildList {
     while(s.step()){context.ensureActive();check(size<10000 && s.getColumnType(0)==1 && s.getLong(0)>0);add(s.getLong(0))}
    }}
  suspend fun verifyLinks()=sql.statement("""WITH linked(evaluation_id) AS (
    SELECT r.evaluation_id FROM risk_alert_receipt r JOIN risk_alert_stream s ON s.stream_key=r.stream_key
     WHERE s.owner_id=?1 AND s.vineyard_id=?2 AND r.evaluation_id IS NOT NULL
    UNION SELECT evaluation_id FROM risk_alert_attempt WHERE owner_id=?1 AND vineyard_id=?2 AND evaluation_id IS NOT NULL)
    SELECT 1 FROM linked l LEFT JOIN disease_risk_evaluation e ON e.evaluation_id=l.evaluation_id
    WHERE e.evaluation_id IS NULL OR e.vineyard_id<>?2 LIMIT 1""") {s ->s.bindJournal(arrayOf<Any?>(owner,request.vineyardId));check(!s.step()) {"Generated evaluation reference is unavailable."}}
  val links=linked()
  verifyLinks()
  context.ensureActive();val inserted=checkNotNull(completeCache()) {"Current weather completion was rejected."};check(inserted in 0..plan.incomingHours);context.ensureActive()
  // The actual DAO must report the same successful request, not another request's publication.
  sql.statement("""SELECT 1 FROM vineyard v JOIN weather_source g ON g.vineyard_id=v.vineyard_id JOIN weather_cache_status s ON s.vineyard_id=v.vineyard_id
   WHERE v.vineyard_id=?1 AND v.user_id=?2 AND v.latitude=?3 AND v.longitude=?4 AND v.time_zone COLLATE BINARY=?5
   AND g.generation COLLATE BINARY=?6 AND s.kind='history' AND s.generation COLLATE BINARY=?6 AND s.token COLLATE BINARY=?7
   AND s.state='succeeded' AND s.attempted_at=?8 AND s.succeeded_at=?9 AND s.latitude=?3 AND s.longitude=?4 AND s.time_zone COLLATE BINARY=?5""") {s ->
   s.bindLong(1,request.vineyardId);s.bindLong(2,owner);s.bindDouble(3,request.latitude);s.bindDouble(4,request.longitude)
   s.bindText(5,request.timeZone);s.bindText(6,request.generation);s.bindText(7,request.token);s.bindLong(8,request.attemptedAt);s.bindLong(9,now);check(s.step() && !s.step())
  }
  check(linked()==links) {"Weather reset changed generated evaluation links."}
  verifyLinks()
  val after=plan.scopes.indices.map {i ->windows[i].associateWith {capture(plan.scopes[i],it)}}
  pendingCount=0
  for((i,scope) in plan.scopes.withIndex()) {
   check(RiskInputGapStore.observe(sql,owner,scope.vineyardId,scope.blockId,scope.diseaseId,scope.modelType)==streams[i]);check(pending(scope)==attempts[i])
  }
  val database=object:RiskAlertJournalDatabase {override suspend fun <T> transaction(block:suspend RiskAlertJournalSql.()->T):T=block(sql)}
  val journal=RiskAlertJournalStore(database,{resourceOwner,actor ->resourceOwner==owner && actor==owner})
  var invalidatedStreams=0;var invalidatedAttempts=0
  for((i,scope) in plan.scopes.withIndex()) {
   fun changed(window:Window)=before[i].getValue(window)!=after[i].getValue(window)
   for((index,stream) in streams[i].withIndex()) {
    context.ensureActive();val evidence=streamEvidence[i][index]
    if(evidence.none {changed(Window(it.window.startInclusive,it.window.endExclusive))})continue
    check(evidence.all {it.result.calculatedAt<=now})
    sql.statement("SELECT max(acted_at) FROM risk_alert_audit WHERE stream_key=?1") {s ->s.bindText(1,stream.scope.canonicalKey);check(s.step() && (s.isNull(0) || s.getLong(0)<=now))}
    check(journal.invalidate(stream.scope,stream.revision,RiskAlertInvalidationReason.WEATHER_REPLACED,owner,now) {}.outcome==JournalOutcome.APPLIED);invalidatedStreams++
   }
   for(attempt in attempts[i])if(changed(attempt.window)) {
    context.ensureActive();check(attempt.captured<=now && attempt.calculated<=now)
    sql.execute("UPDATE risk_alert_attempt SET revision=2,outcome='INVALIDATED',finished_at=?1,evaluation_id=NULL WHERE capture_key=?2 AND revision=1 AND outcome='CAPTURED'",now,attempt.key)
    sql.statement("SELECT changes()") {check(it.step() && it.getLong(0)==1L)};invalidatedAttempts++
   }
  }
  context.ensureActive();return RiskWeatherCompletionOutcome(inserted,invalidatedStreams,invalidatedAttempts)
 }
}

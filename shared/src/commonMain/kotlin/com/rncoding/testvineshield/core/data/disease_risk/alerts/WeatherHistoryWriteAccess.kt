package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.data.local.database.daos.*
import com.rncoding.testvineshield.core.data.local.database.entities.WeatherHistoryEntity
import com.rncoding.testvineshield.core.domain.security.*
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.time.AppClock
import androidx.room.RoomDatabase
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class WeatherHistoryAuthorityUnavailable:IllegalStateException("Original weather session authority is unavailable.")
internal abstract class PreparedWeatherHistoryWrite {abstract val request:WeatherCacheRequest}
internal interface WeatherHistoryWriteAccess {
 suspend fun begin(vineyard:Long,latitude:Double,longitude:Double,zone:String):PreparedWeatherHistoryWrite?
 suspend fun complete(prepared:PreparedWeatherHistoryWrite,rows:List<WeatherHistoryEntity>,fetchedAt:Long):Int?
 suspend fun fail(prepared:PreparedWeatherHistoryWrite,code:String)
}
internal interface RiskWeatherCacheOperations {
 suspend fun begin(vineyard:Long,latitude:Double,longitude:Double,zone:String,now:Long):WeatherCacheRequest?
 suspend fun complete(request:WeatherCacheRequest,rows:List<WeatherHistoryEntity>,now:Long):Int?
 suspend fun fail(request:WeatherCacheRequest,code:String)
}
/** Begin guard releases before HTTP. Completion/failure reuse the issued original permit only. */
internal class RoomWeatherHistoryWriteAccess internal constructor(private val transactions:RiskSnapshotTransactions,
 private val cache:RiskWeatherCacheOperations,private val sessions:SessionManager,private val clock:AppClock):WeatherHistoryWriteAccess {
 constructor(database:RoomDatabase,dao:WeatherCacheDao,sessions:SessionManager,clock:AppClock):this(RoomRiskSnapshotTransactions(database),object:RiskWeatherCacheOperations {
  override suspend fun begin(vineyard:Long,latitude:Double,longitude:Double,zone:String,now:Long)=dao.begin(vineyard,latitude,longitude,zone,"history",now)
  override suspend fun complete(request:WeatherCacheRequest,rows:List<WeatherHistoryEntity>,now:Long)=dao.completeHistoryPreservingGenerated(request,rows,now)
  override suspend fun fail(request:WeatherCacheRequest,code:String)=dao.fail(request,code)
 },sessions,clock)
 private val issuer=Any()
 private class Ticket(val issuer:Any,val permit:SessionOperationPermit,override val request:WeatherCacheRequest):PreparedWeatherHistoryWrite() {
  val mutex=Mutex();var completionUsed=false;var failureUsed=false;var published=false
 }
 private fun ticket(prepared:PreparedWeatherHistoryWrite):Ticket {
  val ticket=prepared as? Ticket ?:throw WeatherHistoryAuthorityUnavailable()
  if(ticket.issuer!==issuer)throw WeatherHistoryAuthorityUnavailable();return ticket
 }
 private suspend fun <T> guarded(permit:SessionOperationPermit,block:suspend()->T):T=when(val result=sessions.withOperationPermit(permit,block)) {
  is Result.Error ->throw WeatherHistoryAuthorityUnavailable();is Result.Success ->result.data
 }
 override suspend fun begin(vineyard:Long,latitude:Double,longitude:Double,zone:String):PreparedWeatherHistoryWrite? {
  require(vineyard>0 && latitude.isFinite() && latitude in -90.0..90.0 && longitude.isFinite() && longitude in -180.0..180.0 && zone.isNotBlank() && zone.encodeToByteArray(throwOnInvalidSequence=true).size<=128)
  val inherited=currentCoroutineContext()[RiskEvaluationSessionContext]
  if(inherited!=null && inherited.vineyardId!=vineyard)throw WeatherHistoryAuthorityUnavailable()
  val permit=inherited?.permit ?:run {
   val session=when(val read=sessions.getSession()) {is Result.Error ->throw WeatherHistoryAuthorityUnavailable();is Result.Success ->read.data ?:throw WeatherHistoryAuthorityUnavailable()}
   when(val issued=sessions.issueOperationPermit(session.userId)) {is Result.Error ->throw WeatherHistoryAuthorityUnavailable();is Result.Success ->issued.data}
  }
  return guarded(permit) {transactions.write {sql ->
   sql.statement("SELECT user_id FROM vineyard WHERE vineyard_id=?1") {s ->s.bindLong(1,vineyard);check(s.step() && s.getLong(0)==permit.userId && !s.step()) {"Weather vineyard is unavailable."}}
   val request=cache.begin(vineyard,latitude,longitude,zone,clock.nowMillis()) ?:return@write null
   check(request.ownerId==permit.userId && request.vineyardId==vineyard && request.kind=="history")
   Ticket(issuer,permit,request)
  }}
 }
 override suspend fun complete(prepared:PreparedWeatherHistoryWrite,rows:List<WeatherHistoryEntity>,fetchedAt:Long):Int? {
  val ticket=ticket(prepared);require(rows.size<=50000);val frozen=rows.toList()
  require(frozen.size<=50000 && frozen.all {it.vineyardId==ticket.request.vineyardId})
  return ticket.mutex.withLock {
   if(ticket.completionUsed || ticket.failureUsed || ticket.published)return@withLock null
   ticket.completionUsed=true
   guarded(ticket.permit) {transactions.write {sql ->
    val completedAt=clock.nowMillis();check(completedAt>=fetchedAt)
    RiskWeatherCompletionStore.complete(sql,ticket.request,ticket.permit.userId,frozen.map {it.timestamp},completedAt) {cache.complete(ticket.request,frozen,completedAt)}?.inserted
   }}.also {if(it!=null)ticket.published=true}
  }
 }
 override suspend fun fail(prepared:PreparedWeatherHistoryWrite,code:String) {
  val ticket=ticket(prepared)
  ticket.mutex.withLock {
   if(ticket.failureUsed || ticket.published)return@withLock
   ticket.failureUsed=true
   guarded(ticket.permit) {transactions.write {sql ->
    val owned=sql.statement("SELECT user_id FROM vineyard WHERE vineyard_id=?1") {s ->s.bindLong(1,ticket.request.vineyardId);s.step() && s.getLong(0)==ticket.permit.userId}
    if(owned)cache.fail(ticket.request,code.take(40))
    currentCoroutineContext().ensureActive()
   }}
  }
 }
}

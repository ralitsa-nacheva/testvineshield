package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.data.local.database.daos.WeatherCacheDao
import com.rncoding.testvineshield.core.domain.datamodels.VineyardDomainModel
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskEvaluationCoordinator
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.security.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.TimeZone

internal class VineyardContextAuthorityUnavailable:IllegalStateException("Vineyard edit authority is unavailable.")
internal interface VineyardContextWrites {suspend fun update(vineyard:VineyardDomainModel):Int}

/** Capture original authority BEFORE queueing. Evaluation gate -> session guard -> one writer;
 * neither session guard nor connection is retained while waiting for the evaluation gate.
 * Trusted callback performs the scoped ordinary DAO update on the same confined Room writer.
 */
internal class RiskVineyardContextWriter(private val transactions:RiskSnapshotTransactions,private val sessions:SessionManager,
 private val clock:AppClock,private val coordinator:DiseaseRiskEvaluationCoordinator,
 private val write:suspend(RiskAlertJournalSql,VineyardDomainModel)->Int):VineyardContextWrites {
 private data class Context(val latitude:Double,val longitude:Double,val zone:String,val elevation:Double?)
 private fun normalized(value:Double)=if(value==0.0)0.0 else value
 private fun target(v:VineyardDomainModel):Context {
  require(v.vineyardId>0 && v.userId>0 && v.latitude.isFinite() && v.latitude in -90.0..90.0 && v.longitude.isFinite() && v.longitude in -180.0..180.0)
  require(v.elevation==null || v.elevation.isFinite())
  require(v.timeZone.encodeToByteArray(throwOnInvalidSequence=true).size in 1..128);TimeZone.of(v.timeZone)
  return Context(normalized(v.latitude),normalized(v.longitude),v.timeZone,v.elevation?.let(::normalized))
 }
 private suspend fun read(sql:RiskAlertJournalSql,v:VineyardDomainModel):Context?=sql.statement("""SELECT latitude,longitude,elevation,typeof(time_zone),length(CAST(time_zone AS BLOB)),CAST(time_zone AS BLOB)
  FROM vineyard WHERE vineyard_id=?1 AND user_id=?2""") {s ->
  s.bindJournal(arrayOf<Any?>(v.vineyardId,v.userId))
  if(!s.step())null else {
   fun number(i:Int):Double {check(s.getColumnType(i) in 1..2);return s.getDouble(i).also {check(it.isFinite())}.let(::normalized)}
   val lat=number(0);val lon=number(1);val elevation=if(s.isNull(2))null else number(2)
   check(s.getText(3)=="text" && s.getLong(4) in 1..128)
   val zone=s.getBlob(5).decodeToString(throwOnInvalidSequence=true)
   Context(lat,lon,zone,elevation).also {check(!s.step())}
  }
 }
 override suspend fun update(vineyard:VineyardDomainModel):Int {
  val proposed=target(vineyard)
  val inherited=currentCoroutineContext()[RiskEvaluationSessionContext]
  if(inherited!=null && inherited.vineyardId!=vineyard.vineyardId)throw VineyardContextAuthorityUnavailable()
  val permit=inherited?.permit ?:run {
   val session=when(val value=sessions.getSession()) {is Result.Error ->throw VineyardContextAuthorityUnavailable();is Result.Success ->value.data ?:throw VineyardContextAuthorityUnavailable()}
   when(val value=sessions.issueOperationPermit(session.userId)) {is Result.Error ->throw VineyardContextAuthorityUnavailable();is Result.Success ->value.data}
  }
  if(permit.userId!=vineyard.userId)throw VineyardContextAuthorityUnavailable()
  return coordinator.withExclusiveEvaluation {
   val guarded=sessions.withOperationPermit(permit) {transactions.write {sql ->
    currentCoroutineContext().ensureActive()
    val before=read(sql,vineyard) ?:return@write 0
    var affected=0
    suspend fun edit(same:RiskAlertJournalSql) {
     affected=write(same,vineyard);check(affected in 0..1)
     currentCoroutineContext().ensureActive()
     val after=checkNotNull(read(same,vineyard)) {"Vineyard edit changed its parent or owner."}
     check(after==if(affected==0)before else proposed) {"Vineyard edit did not match its requested context."}
     if(after!=before) {
      same.execute("DELETE FROM disease_risk_model_state WHERE vineyard_id=?1",vineyard.vineyardId)
      same.execute("DELETE FROM weather_calculation WHERE vineyard_id=?1",vineyard.vineyardId)
      same.execute(WeatherCacheDao.CLEAR_UNLINKED_EVALUATIONS,vineyard.vineyardId)
     }
    }
    if(before==proposed)edit(sql) else {
     val plan=RiskContextMutationPlanner.select(sql,permit.userId,vineyard.vineyardId)
     val at=clock.nowMillis();check(at>=0)
     if(plan.scopes.isEmpty())edit(sql) else RiskSourceMutationStore.mutate(sql,permit.userId,permit.userId,plan.scopes,RiskSourceMutationKind.CONTEXT,at,::edit)
    }
    currentCoroutineContext().ensureActive();affected
   }}
   when(guarded) {is Result.Error ->throw VineyardContextAuthorityUnavailable();is Result.Success ->guarded.data}
  }
 }
}

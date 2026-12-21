package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.security.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.LocalDate

/** Capture the original permit BEFORE queueing: evaluation gate -> session guard -> one writer.
 * No session guard or Room lease is held while waiting for the evaluation coordinator. */
internal class RiskMonitoringConfigurationWriter(private val transactions:RiskSnapshotTransactions,private val sessions:SessionManager,private val clock:AppClock,private val coordinator:DiseaseRiskEvaluationCoordinator) {
 private suspend fun <T> guarded(vineyard:Long,expectedOwner:Long?=null,operation:suspend(RiskAlertJournalSql,Long)->T):T {
  require(vineyard>0);if(expectedOwner!=null)require(expectedOwner>0)
  val inherited=currentCoroutineContext()[RiskEvaluationSessionContext]
  if(inherited!=null)check(inherited.vineyardId==vineyard) {"Configuration authority belongs to another vineyard."}
  val permit=inherited?.permit ?: run {
   val session=when(val read=sessions.getSession()) {is Result.Error ->error("Configuration session is unavailable.");is Result.Success ->read.data ?:error("An active session is required.")}
   when(val issued=sessions.issueOperationPermit(session.userId)) {is Result.Error ->error("An active session is required.");is Result.Success ->issued.data}
  }
  if(expectedOwner!=null)check(permit.userId==expectedOwner) {"Configuration owner differs from the active session."}
  return coordinator.withExclusiveEvaluation {
   when(val result=sessions.withOperationPermit(permit) {
   transactions.write {sql ->currentCoroutineContext().ensureActive();operation(sql,permit.userId).also {currentCoroutineContext().ensureActive()}}
   }) {is Result.Error ->error("Configuration session authority changed.");is Result.Success ->result.data}
  }
 }
 private suspend fun read(sql:RiskAlertJournalSql,scope:RiskSourceMutationScope):Pair<String,Boolean>? = sql.statement("SELECT monitoring_start_date,enabled,length(CAST(monitoring_start_date AS BLOB)),CAST(monitoring_start_date AS BLOB) FROM disease_risk_monitoring_configuration WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND model_type=?4") {s ->
  s.bindJournal(arrayOf<Any?>(scope.vineyardId,scope.blockId,scope.diseaseId,scope.modelType.name))
  if(!s.step())null else {
   check(s.getColumnType(0)==3 && s.getColumnType(1)==1 && s.getLong(2) in 1..16 && s.getLong(1) in 0..1)
   val date=s.getBlob(3).decodeToString(throwOnInvalidSequence=true);check(LocalDate.parse(date).toString()==date)
   Pair(date,s.getLong(1)==1L).also {check(!s.step())}
  }
 }
 private suspend fun reset(sql:RiskAlertJournalSql,scope:RiskSourceMutationScope) = sql.execute("DELETE FROM disease_risk_model_state WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND model_type=?4",scope.vineyardId,scope.blockId,scope.diseaseId,scope.modelType.name)
 private suspend fun save(sql:RiskAlertJournalSql,owner:Long,scope:RiskSourceMutationScope,date:String,enabled:Boolean) {
  RiskSourceMutationStore.mutate(sql,owner,owner,listOf(scope),RiskSourceMutationKind.CONFIGURATION,clock.nowMillis()) {same ->
   val existing=read(same,scope)
   if(existing!=Pair(date,enabled))same.execute("""INSERT INTO disease_risk_monitoring_configuration(vineyard_id,block_id,disease_id,model_type,monitoring_start_date,enabled)
    VALUES(?1,?2,?3,?4,?5,?6) ON CONFLICT(vineyard_id,block_id,disease_id,model_type)
    DO UPDATE SET monitoring_start_date=excluded.monitoring_start_date,enabled=excluded.enabled""",scope.vineyardId,scope.blockId,scope.diseaseId,scope.modelType.name,date,if(enabled)1L else 0L)
   if(existing==null || existing.first!=date)reset(same,scope)
  }
 }
 suspend fun save(configuration:DiseaseRiskMonitoringConfiguration) {
  val scope=RiskSourceMutationScope(configuration.vineyardId,configuration.blockId,configuration.diseaseId,configuration.modelType)
  guarded(scope.vineyardId) {sql,owner ->save(sql,owner,scope,configuration.monitoringStartDate.toString(),configuration.enabled)}
 }
 suspend fun delete(vineyard:Long,block:Long,disease:Long,type:DiseaseRiskModelType) {
  val scope=RiskSourceMutationScope(vineyard,block,disease,type)
  guarded(vineyard) {sql,owner ->RiskSourceMutationStore.mutate(sql,owner,owner,listOf(scope),RiskSourceMutationKind.CONFIGURATION,clock.nowMillis()) {same ->
   reset(same,scope)
   same.execute("DELETE FROM disease_risk_monitoring_configuration WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND model_type=?4",vineyard,block,disease,type.name)
  }}
 }
 suspend fun saveBotrytisDraft(owner:Long,vineyard:Long,block:Long,date:LocalDate):MonitoringDraftSaveOutcome = guarded(vineyard,owner) {sql,actor ->
  val owns=sql.statement("SELECT 1 FROM block b JOIN vineyard v ON v.vineyard_id=b.vineyard_id WHERE v.user_id=?1 AND v.vineyard_id=?2 AND b.block_id=?3") {s ->s.bindJournal(arrayOf<Any?>(actor,vineyard,block));s.step()}
  if(!owns)return@guarded MonitoringDraftSaveOutcome.BLOCK_UNAVAILABLE
  val disease=sql.statement("SELECT disease_id FROM disease WHERE code=?1 AND is_predefined=1 AND workspace_id IS NULL ORDER BY disease_id LIMIT 2") {s ->
   s.bindText(1,DiseaseCatalogueCodes.GRAPE_BOTRYTIS);if(!s.step())null else s.getLong(0).also {check(!s.step()) {"Built-in Botrytis catalogue is ambiguous."}}
  } ?:return@guarded MonitoringDraftSaveOutcome.DISEASE_UNAVAILABLE
  val scope=RiskSourceMutationScope(vineyard,block,disease,DiseaseRiskModelType.BOTRYTIS)
  val existing=read(sql,scope)
  if(existing?.second==true)return@guarded MonitoringDraftSaveOutcome.ALREADY_ENABLED
  save(sql,actor,scope,date.toString(),false);MonitoringDraftSaveOutcome.SAVED
 }
}

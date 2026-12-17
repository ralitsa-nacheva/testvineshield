package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.alerts.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.LocalDate

internal enum class ConsentWriteOutcome { APPLIED, NO_CHANGE, STALE_REVISION, STALE_CONFIGURATION }
internal data class ConsentWriteResult(val outcome: ConsentWriteOutcome, val snapshot: RiskAlertConsentSnapshot)

/** SQL kernel only. Caller MUST enter a SessionManager permit guard BEFORE its immediate writer
 * transaction, and call this kernel on that same connection. No session I/O inside this kernel.
 * Current policy permits only the owner as actor; role/membership permissions are future work.
 */
internal class RiskAlertConsentStore {
    private val policy = RiskAlertConsentPolicy.VERSION
    private data class Configuration(val start: LocalDate, val enabled: Boolean)
    private data class Stored(val revision: Long, val granted: Boolean, val start: LocalDate,
        val modelVersion: String, val policyVersion: String, val actor: Long?, val at: Long, val action: RiskAlertConsentAction)
    private fun args(scope: RiskAlertConsentScope) = arrayOf<Any?>(scope.ownerId,scope.vineyardId,scope.blockId,scope.diseaseId,scope.modelType.name)

    private suspend fun configuration(sql: RiskAlertJournalSql, scope: RiskAlertConsentScope, actorId: Long): Configuration {
        require(actorId == scope.ownerId) { "Consent requires the current owner actor." }
        currentCoroutineContext().ensureActive()
        return sql.statement("""SELECT CAST(c.monitoring_start_date AS BLOB),length(CAST(c.monitoring_start_date AS BLOB)),c.enabled FROM disease_risk_monitoring_configuration c
            JOIN vineyard v ON v.vineyard_id=c.vineyard_id
            JOIN block b ON b.block_id=c.block_id AND b.vineyard_id=v.vineyard_id
            JOIN disease d ON d.disease_id=c.disease_id
            WHERE v.user_id=?1 AND c.vineyard_id=?2 AND c.block_id=?3 AND c.disease_id=?4 AND c.model_type=?5
            AND (d.is_predefined=1 OR d.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id=?1))""") {
            it.bindJournal(args(scope));check(it.step()) { "Consent scope is unavailable." }
            check(it.getColumnType(0)==4 && it.getColumnType(1)==1 && it.getColumnType(2)==1)
            check(it.getLong(1) in 1..16)
            val start=it.getBlob(0).decodeToString(throwOnInvalidSequence=true)
            val enabled=it.getLong(2);check(enabled==0L || enabled==1L)
            val value=Configuration(LocalDate.parse(start),enabled==1L);check(!it.step());value
        }
    }
    private suspend fun stored(sql: RiskAlertJournalSql, scope: RiskAlertConsentScope): Stored? = sql.statement("""SELECT revision,enabled,
        CAST(monitoring_start_date AS BLOB),CAST(model_version AS BLOB),CAST(policy_version AS BLOB),updated_by,updated_at,
        length(CAST(monitoring_start_date AS BLOB)),length(CAST(model_version AS BLOB)),length(CAST(policy_version AS BLOB)),CAST(last_action AS BLOB),length(CAST(last_action AS BLOB))
        FROM risk_alert_consent WHERE owner_id=?1 AND vineyard_id=?2 AND block_id=?3 AND disease_id=?4 AND model_type=?5""") {
        it.bindJournal(args(scope))
        if(!it.step()) null else {
            check(listOf(0,1,6).all { i -> it.getColumnType(i)==1 })
            check(listOf(2,3,4).all { i -> it.getColumnType(i)==4 })
            check(it.getLong(7) in 1..16 && it.getLong(8) in 1..128 && it.getLong(9) in 1..128)
            val revision=it.getLong(0);val enabled=it.getLong(1);val actor=if(it.isNull(5)) null else {check(it.getColumnType(5)==1);it.getLong(5)};val at=it.getLong(6)
            check(it.getLong(11) in 1..64 && it.getColumnType(10)==4)
            val action=RiskAlertConsentAction.valueOf(it.getBlob(10).decodeToString(throwOnInvalidSequence=true))
            check(revision>0 && enabled in 0..1 && at>=0)
            check(if(action==RiskAlertConsentAction.USER_DECISION) actor==scope.ownerId else actor==null && enabled==0L)
            val row=Stored(revision,enabled==1L,LocalDate.parse(it.getBlob(2).decodeToString(throwOnInvalidSequence=true)),it.getBlob(3).decodeToString(throwOnInvalidSequence=true),it.getBlob(4).decodeToString(throwOnInvalidSequence=true),actor,at,action)
            check(!it.step());row
        }
    }
    private fun snapshot(scope: RiskAlertConsentScope, configuration: Configuration, stored: Stored?): RiskAlertConsentSnapshot =
        RiskAlertConsentSnapshot(stored?.revision ?: 0,stored?.granted ?: false,
            stored?.granted==true && configuration.enabled && stored.start==configuration.start &&
                configuration.start==scope.monitoringStartDate && stored.modelVersion==scope.modelVersion && stored.policyVersion==policy,
            stored?.actor,stored?.at,stored?.action)

    suspend fun read(sql: RiskAlertJournalSql, scope: RiskAlertConsentScope, actorId: Long): RiskAlertConsentSnapshot {
        val configuration=configuration(sql,scope,actorId)
        return snapshot(scope,configuration,stored(sql,scope))
    }

    /** Atomicity is supplied by the caller's immediate transaction. Never expose a raw SQL handle to UI. */
    suspend fun decide(sql: RiskAlertJournalSql, scope: RiskAlertConsentScope, actorId: Long,
        expectedRevision: Long, enabled: Boolean, actedAt: Long): ConsentWriteResult {
        require(expectedRevision>=0 && actedAt>=0)
        val configuration=configuration(sql,scope,actorId)
        val current=stored(sql,scope);val before=snapshot(scope,configuration,current)
        if(before.revision!=expectedRevision) return ConsentWriteResult(ConsentWriteOutcome.STALE_REVISION,before)
        if(configuration.start!=scope.monitoringStartDate) return ConsentWriteResult(ConsentWriteOutcome.STALE_CONFIGURATION,before)
        check(!enabled || configuration.enabled) { "Enable monitoring before granting automatic alerts." }
        if(current!=null && current.granted==enabled && current.start==configuration.start && current.modelVersion==scope.modelVersion && current.policyVersion==policy)
            return ConsentWriteResult(ConsentWriteOutcome.NO_CHANGE,before)
        check(expectedRevision<Long.MAX_VALUE) { "Consent revision exhausted." }
        val next=Stored(expectedRevision+1,enabled,configuration.start,scope.modelVersion,policy,actorId,actedAt,RiskAlertConsentAction.USER_DECISION)
        val values=arrayOf<Any?>(*args(scope),next.revision,if(enabled) 1L else 0L,next.start.toString(),next.modelVersion,policy,actorId,actedAt,RiskAlertConsentAction.USER_DECISION.name)
        if(current==null) sql.execute("""INSERT INTO risk_alert_consent(owner_id,vineyard_id,block_id,disease_id,model_type,
            revision,enabled,monitoring_start_date,model_version,policy_version,updated_by,updated_at,last_action)
            VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13)""",*values)
        else {
            sql.execute("""UPDATE risk_alert_consent SET revision=?6,enabled=?7,monitoring_start_date=?8,model_version=?9,policy_version=?10,updated_by=?11,updated_at=?12,last_action=?13
                WHERE owner_id=?1 AND vineyard_id=?2 AND block_id=?3 AND disease_id=?4 AND model_type=?5 AND revision=?14""",*arrayOf<Any?>(*values,expectedRevision))
            check(sql.changed()==1L) { "Concurrent consent update." }
        }
        sql.execute("""INSERT INTO risk_alert_consent_audit(owner_id,vineyard_id,block_id,disease_id,model_type,revision,
            enabled,monitoring_start_date,model_version,policy_version,actor_id,acted_at,action)
            VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13)""",*values)
        currentCoroutineContext().ensureActive()
        return ConsentWriteResult(ConsentWriteOutcome.APPLIED,snapshot(scope,configuration,next))
    }
}

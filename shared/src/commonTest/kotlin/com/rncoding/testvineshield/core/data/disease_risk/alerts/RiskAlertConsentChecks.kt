package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.sqlite.*
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.*
import kotlinx.coroutines.*
import kotlinx.datetime.LocalDate
import kotlin.test.*

/** Native wrappers own driver/files; no @Test or native initializer in commonTest. */
internal class RiskAlertConsentChecks(private val driver:SQLiteDriver,private val path:String) {
    private val store=RiskAlertConsentStore()
    private val scope=RiskAlertConsentScope(1,2,3,4,DiseaseRiskModelType.DOWNY_MILDEW_SECONDARY,"model-v1",LocalDate(2026,12,1))
    fun initialize()=driver.open(path).use {c ->
        c.execSQL("PRAGMA foreign_keys=ON")
        c.execSQL("CREATE TABLE user(user_id INTEGER PRIMARY KEY)")
        c.execSQL("CREATE TABLE vineyard(vineyard_id INTEGER PRIMARY KEY,user_id INTEGER)")
        c.execSQL("CREATE TABLE block(block_id INTEGER PRIMARY KEY,vineyard_id INTEGER)")
        c.execSQL("CREATE TABLE workspace(workspace_id INTEGER PRIMARY KEY,owner_user_id INTEGER)")
        c.execSQL("CREATE TABLE disease(disease_id INTEGER PRIMARY KEY,is_predefined INTEGER,workspace_id INTEGER)")
        c.execSQL("CREATE TABLE disease_risk_monitoring_configuration(vineyard_id INTEGER,block_id INTEGER,disease_id INTEGER,model_type TEXT,monitoring_start_date TEXT,enabled INTEGER,PRIMARY KEY(vineyard_id,block_id,disease_id,model_type))")
        for(sql in RiskAlertConsentSchema.statements)c.execSQL(sql)
        c.execSQL("INSERT INTO user VALUES(1),(9)")
        c.execSQL("INSERT INTO vineyard VALUES(2,1)");c.execSQL("INSERT INTO block VALUES(3,2)")
        c.execSQL("INSERT INTO workspace VALUES(8,9)");c.execSQL("INSERT INTO disease VALUES(4,1,NULL)")
        c.execSQL("INSERT INTO disease_risk_monitoring_configuration VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','2026-12-01',1)")
    }
    private suspend fun <T> transaction(action:suspend(RiskAlertJournalSql)->T):T=driver.open(path).use {c ->
        c.execSQL("PRAGMA foreign_keys=ON");c.execSQL("BEGIN IMMEDIATE")
        val sql=object : RiskAlertJournalSql { override suspend fun <R> statement(sql:String,block:(SQLiteStatement)->R):R=c.prepare(sql).use(block) }
        try {val result=action(sql);currentCoroutineContext().ensureActive();c.execSQL("COMMIT");result}
        catch(t:Throwable) {try {c.execSQL("ROLLBACK")} catch(r:Throwable){t.addSuppressed(r)};throw t}
    }
    private fun mutate(sql:String)=driver.open(path).use {it.execSQL("PRAGMA foreign_keys=ON");it.execSQL(sql)}
    private fun count(table:String)=driver.open(path).use {c -> c.prepare("SELECT count(*) FROM $table").use {check(it.step());it.getLong(0)}}
    private suspend fun read(s:RiskAlertConsentScope=scope)=transaction {store.read(it,s,s.ownerId)}
    private suspend fun decide(enabled:Boolean,revision:Long=0,s:RiskAlertConsentScope=scope)=transaction {store.decide(it,s,s.ownerId,revision,enabled,100)}
    suspend fun absentDecisionIsOffWithoutCreatingRows() {val value=read();assertEquals(0L,value.revision);assertFalse(value.granted);assertFalse(value.effective);assertNull(value.updatedBy);assertEquals(0L,count("risk_alert_consent"))}
    suspend fun explicitGrantStoresActorAndAudit() {val value=decide(true);assertEquals(ConsentWriteOutcome.APPLIED,value.outcome);assertTrue(value.snapshot.effective);assertEquals(1L,value.snapshot.updatedBy);assertEquals(100L,value.snapshot.updatedAt);assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun monitoringEnabledDoesNotCreateConsent() {assertFalse(read().effective);assertEquals(0L,count("risk_alert_consent_audit"))}
    suspend fun anotherActorCannotGrant() {assertFails {transaction {store.decide(it,scope,9,0,true,100)}};assertEquals(0L,count("risk_alert_consent"))}
    suspend fun anotherOwnerCannotReadOrGrant() {assertFails {read(scope.copy(ownerId=9))};assertFails {decide(true,s=scope.copy(ownerId=9))};assertEquals(0L,count("risk_alert_consent"))}
    suspend fun crossWorkspaceDiseaseIsRejected() {mutate("UPDATE disease SET is_predefined=0,workspace_id=8");assertFails {decide(true)};assertEquals(0L,count("risk_alert_consent"))}
    suspend fun disabledMonitoringCannotGrantButCanRecordOff() {mutate("UPDATE disease_risk_monitoring_configuration SET enabled=0");assertFails {decide(true)};assertFalse(decide(false).snapshot.effective);assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun staleRevisionCannotOverwriteGrant() {decide(true);val stale=decide(false);assertEquals(ConsentWriteOutcome.STALE_REVISION,stale.outcome);assertTrue(read().effective);assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun identicalDecisionDoesNotInventAnotherAuditEvent() {decide(true);assertEquals(ConsentWriteOutcome.NO_CHANGE,decide(true,1).outcome);assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun revocationSurvivesFreshConnection() {decide(true);decide(false,1);val result=read();assertEquals(2L,result.revision);assertFalse(result.effective);assertEquals(2L,count("risk_alert_consent_audit"))}
    suspend fun changedStartDateDeniesOldConsentAndOldDialog() {decide(true);mutate("UPDATE disease_risk_monitoring_configuration SET monitoring_start_date='2026-12-02'");assertFalse(read().effective);assertEquals(ConsentWriteOutcome.STALE_CONFIGURATION,decide(true,1).outcome);assertFalse(read(scope.copy(monitoringStartDate=LocalDate(2026,12,2))).effective)}
    suspend fun changedModelRequiresExplicitNewDecision() {decide(true);val revised=scope.copy(modelVersion="model-v2");assertFalse(read(revised).effective);assertTrue(decide(true,1,revised).snapshot.effective);assertFalse(read().effective);assertEquals(2L,count("risk_alert_consent_audit"))}
    suspend fun failureAfterAuditRollsBackDecisionAndHistory() {assertFails {transaction {store.decide(it,scope,1,0,true,100);error("controlled after audit")}};assertEquals(0L,count("risk_alert_consent"));assertEquals(0L,count("risk_alert_consent_audit"))}
    suspend fun cancellationAfterAuditRollsBackDecisionAndHistory() {assertFailsWith<CancellationException> {transaction {store.decide(it,scope,1,0,true,100);throw CancellationException("controlled")}};assertEquals(0L,count("risk_alert_consent"));assertEquals(0L,count("risk_alert_consent_audit"))}
    suspend fun repeatedChangesHaveMonotonicRevisions() {decide(true);decide(false,1);assertEquals(3L,decide(true,2).snapshot.revision);assertEquals(3L,count("risk_alert_consent_audit"))}
    suspend fun deletedConfigurationCascadesConsentAndAudit() {decide(true);mutate("DELETE FROM disease_risk_monitoring_configuration");assertEquals(0L,count("risk_alert_consent"));assertEquals(0L,count("risk_alert_consent_audit"))}
    suspend fun oversizedStoredVersionFailsBeforeTextMaterialization() {decide(true);mutate("UPDATE risk_alert_consent SET model_version=printf('%.*c',1048577,'x')");assertFails {read()}}
    suspend fun malformedStoredUtf8IsRejected() {decide(true);mutate("UPDATE risk_alert_consent SET model_version=CAST(X'FF' AS TEXT)");assertFails {read()}}
    suspend fun auditInsertFailureRollsBackDecision() {
        mutate("CREATE TRIGGER reject_consent_audit BEFORE INSERT ON risk_alert_consent_audit BEGIN SELECT RAISE(ABORT,'controlled audit failure'); END")
        assertFails {decide(true)};assertEquals(0L,count("risk_alert_consent"));assertEquals(0L,count("risk_alert_consent_audit"))
    }
    suspend fun failedRevocationDoesNotLosePriorDecisionOrAudit() {
        decide(true)
        mutate("CREATE TRIGGER reject_consent_audit BEFORE INSERT ON risk_alert_consent_audit BEGIN SELECT RAISE(ABORT,'controlled audit failure'); END")
        assertFails {decide(false,1)};assertTrue(read().effective);assertEquals(1L,read().revision);assertEquals(1L,count("risk_alert_consent_audit"))
    }

}

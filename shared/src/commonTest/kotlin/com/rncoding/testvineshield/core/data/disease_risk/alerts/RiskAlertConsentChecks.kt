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
        c.execSQL("CREATE TABLE vineyard(vineyard_id INTEGER PRIMARY KEY,user_id INTEGER,latitude REAL,longitude REAL,time_zone TEXT,elevation REAL)")
        c.execSQL("CREATE TABLE block(block_id INTEGER PRIMARY KEY,vineyard_id INTEGER)")
        c.execSQL("CREATE TABLE workspace(workspace_id INTEGER PRIMARY KEY,owner_user_id INTEGER)")
        c.execSQL("CREATE TABLE disease(disease_id INTEGER PRIMARY KEY,is_predefined INTEGER,workspace_id INTEGER,code TEXT)")
        c.execSQL("CREATE TABLE disease_risk_monitoring_configuration(vineyard_id INTEGER,block_id INTEGER,disease_id INTEGER,model_type TEXT,monitoring_start_date TEXT,enabled INTEGER,PRIMARY KEY(vineyard_id,block_id,disease_id,model_type))")
        c.execSQL("CREATE TABLE disease_risk_model_state(vineyard_id INTEGER,block_id INTEGER,disease_id INTEGER,model_type TEXT,model_version TEXT,PRIMARY KEY(vineyard_id,block_id,disease_id,model_type))")
        for(sql in RiskAlertConsentSchema.statements+RiskAlertConsentRevocationSchema.statements)c.execSQL(sql)
        c.execSQL("INSERT INTO user VALUES(1),(9)")
        c.execSQL("INSERT INTO vineyard VALUES(2,1,42,23,'UTC',100)");c.execSQL("INSERT INTO block VALUES(3,2)")
        c.execSQL("INSERT INTO workspace VALUES(8,9)");c.execSQL("INSERT INTO disease VALUES(4,1,NULL,'disease')")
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
    suspend fun changedStartDateDeniesOldConsentAndOldDialog() {decide(true);mutate("UPDATE disease_risk_monitoring_configuration SET monitoring_start_date='2026-12-02'");assertFalse(read().effective);assertEquals(ConsentWriteOutcome.STALE_CONFIGURATION,decide(true,read().revision).outcome);assertFalse(read(scope.copy(monitoringStartDate=LocalDate(2026,12,2))).effective)}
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

    private fun assertRevoked(action:RiskAlertConsentAction) = driver.open(path).use {c ->
        c.prepare("SELECT enabled,updated_by,last_action,revision FROM risk_alert_consent").use {
            assertTrue(it.step());assertEquals(0L,it.getLong(0));assertTrue(it.isNull(1));assertEquals(action.name,it.getText(2));assertEquals(2L,it.getLong(3))
        }
        c.prepare("SELECT actor_id,action FROM risk_alert_consent_audit WHERE revision=2").use {
            assertTrue(it.step());assertTrue(it.isNull(0));assertEquals(action.name,it.getText(1));assertFalse(it.step())
        }
    }
    suspend fun monitoringOffOnCannotReviveGrant() {decide(true);mutate("UPDATE disease_risk_monitoring_configuration SET enabled=0");mutate("UPDATE disease_risk_monitoring_configuration SET enabled=1");assertRevoked(RiskAlertConsentAction.MONITORING_CHANGED);assertFalse(read().effective)}
    suspend fun dateChangeAndReturnCannotReviveGrant() {decide(true);mutate("UPDATE disease_risk_monitoring_configuration SET monitoring_start_date='2026-12-02'");mutate("UPDATE disease_risk_monitoring_configuration SET monitoring_start_date='2026-12-01'");assertFalse(read().effective);assertRevoked(RiskAlertConsentAction.MONITORING_CHANGED)}
    suspend fun ownerTransferAndReturnCannotReviveGrant() {decide(true);mutate("UPDATE vineyard SET user_id=9");mutate("UPDATE vineyard SET user_id=1");assertFalse(read().effective);assertRevoked(RiskAlertConsentAction.VINEYARD_CHANGED)}
    suspend fun locationChangeAndReturnCannotReviveGrant() {decide(true);mutate("UPDATE vineyard SET latitude=43");mutate("UPDATE vineyard SET latitude=42");assertFalse(read().effective);assertRevoked(RiskAlertConsentAction.VINEYARD_CHANGED)}
    suspend fun noOpSourceUpdatesDoNotRevokeOrAudit() {decide(true);mutate("UPDATE vineyard SET latitude=latitude");mutate("UPDATE disease_risk_monitoring_configuration SET enabled=enabled");assertTrue(read().effective);assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun modelStateMismatchRevokesWithoutInventingActor() {decide(true);mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','model-v2')");assertFalse(read().effective);assertRevoked(RiskAlertConsentAction.MODEL_CHANGED)}
    suspend fun matchingModelStateDoesNotRevokeConsent() {decide(true);mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','model-v1')");assertTrue(read().effective);assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun modelUpdateAndReturnCannotReviveConsent() {decide(true);mutate("INSERT INTO disease_risk_model_state VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','model-v1')");mutate("UPDATE disease_risk_model_state SET model_version='model-v2'");mutate("UPDATE disease_risk_model_state SET model_version='model-v1'");assertFalse(read().effective);assertRevoked(RiskAlertConsentAction.MODEL_CHANGED)}
    suspend fun catalogueChangeAndReturnCannotReviveConsent() {decide(true);mutate("UPDATE disease SET workspace_id=8,is_predefined=0");mutate("UPDATE disease SET workspace_id=NULL,is_predefined=1");assertFalse(read().effective);assertRevoked(RiskAlertConsentAction.CATALOGUE_CHANGED)}
    suspend fun explicitRegrantAfterRevocationRecordsRealOwner() {decide(true);mutate("UPDATE disease_risk_monitoring_configuration SET enabled=0");mutate("UPDATE disease_risk_monitoring_configuration SET enabled=1");val fresh=decide(true,2).snapshot;assertTrue(fresh.effective);assertEquals(3L,fresh.revision);assertEquals(1L,fresh.updatedBy);assertEquals(RiskAlertConsentAction.USER_DECISION,fresh.lastAction);assertEquals(3L,count("risk_alert_consent_audit"))}
    suspend fun auditFailureAbortsSourceMutationAndRevocation() {decide(true);mutate("CREATE TRIGGER reject_system_audit BEFORE INSERT ON risk_alert_consent_audit WHEN NEW.action<>'USER_DECISION' BEGIN SELECT RAISE(ABORT,'controlled'); END");assertFails {mutate("UPDATE vineyard SET latitude=43")};assertTrue(read().effective);assertEquals(1L,count("risk_alert_consent_audit"));driver.open(path).use {c ->c.prepare("SELECT latitude FROM vineyard WHERE vineyard_id=2").use {check(it.step());assertEquals(42.0,it.getDouble(0))}}}
    suspend fun outerRollbackRestoresSourceConsentAndAudit() {decide(true);assertFails {transaction {it.execute("UPDATE vineyard SET latitude=43");error("controlled outer rollback")}};assertTrue(read().effective);assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun revisionExhaustionAbortsSourceChange() {decide(true);mutate("UPDATE risk_alert_consent SET revision=9223372036854775807");assertFails {mutate("UPDATE vineyard SET latitude=43")};driver.open(path).use {c ->c.prepare("SELECT latitude FROM vineyard WHERE vineyard_id=2").use {check(it.step());assertEquals(42.0,it.getDouble(0))}}}
    suspend fun otherVineyardDoesNotRevokeConsent() {decide(true);mutate("INSERT INTO vineyard VALUES(20,9,40,20,'UTC',0)");mutate("UPDATE vineyard SET latitude=41 WHERE vineyard_id=20");assertTrue(read().effective);assertEquals(1L,count("risk_alert_consent_audit"))}

    suspend fun workspaceTransferAndReturnCannotReviveConsent() {mutate("INSERT INTO workspace VALUES(7,1)");mutate("UPDATE disease SET is_predefined=0,workspace_id=7");decide(true);mutate("UPDATE workspace SET owner_user_id=9 WHERE workspace_id=7");mutate("UPDATE workspace SET owner_user_id=1 WHERE workspace_id=7");assertFalse(read().effective);assertRevoked(RiskAlertConsentAction.CATALOGUE_CHANGED)}
    suspend fun blockMoveAndReturnCannotReviveConsent() {mutate("INSERT INTO vineyard VALUES(20,9,40,20,'UTC',0)");decide(true);mutate("UPDATE block SET vineyard_id=20");mutate("UPDATE block SET vineyard_id=2");assertFalse(read().effective);assertRevoked(RiskAlertConsentAction.VINEYARD_CHANGED)}
    suspend fun systemRevocationCannotCarryHumanActor() {decide(true);assertFails {mutate("UPDATE risk_alert_consent SET enabled=0,revision=2,last_action='VINEYARD_CHANGED',updated_by=1")};assertTrue(read().effective);assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun unrelatedWeatherRowsDoNotRevokeConsent() {decide(true);mutate("CREATE TABLE weather_history(weather_id INTEGER PRIMARY KEY,temperature_2m REAL)");mutate("INSERT INTO weather_history VALUES(1,20)");mutate("UPDATE weather_history SET temperature_2m=21");assertTrue(read().effective);assertEquals(1L,count("risk_alert_consent_audit"))}

    suspend fun historicalCaptureRetainsOriginalGrantAndSystemAudit() {decide(true);mutate("UPDATE disease_risk_monitoring_configuration SET enabled=0");val values=transaction {captureRiskConsentHistory(it,1,10,1_000_000)};assertEquals(1,values.size);assertEquals(2L,values.single().origin.revision);assertTrue(values.single().body.contains("MONITORING_CHANGED"));assertFalse(read().effective)}
    suspend fun historicalCaptureDoesNotExportOtherOwner() {decide(true);assertTrue(transaction {captureRiskConsentHistory(it,9,10,1_000_000)}.isEmpty());assertTrue(read().effective)}
    suspend fun historicalCaptureLimitsRejectRatherThanTruncate() {decide(true);assertFails {transaction {captureRiskConsentHistory(it,1,0,1_000_000)}};assertFails {transaction {captureRiskConsentHistory(it,1,10,1)}};assertTrue(read().effective)}
    suspend fun historicalCaptureRequiresCompleteAudit() {decide(true);mutate("DELETE FROM risk_alert_consent_audit");assertFails {transaction {captureRiskConsentHistory(it,1,10,1_000_000)}};assertEquals(1L,count("risk_alert_consent"))}

}

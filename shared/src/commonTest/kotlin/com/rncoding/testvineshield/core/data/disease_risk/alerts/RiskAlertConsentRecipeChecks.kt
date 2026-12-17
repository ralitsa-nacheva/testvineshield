package com.rncoding.testvineshield.core.data.disease_risk.alerts

import androidx.sqlite.*
import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import com.rncoding.testvineshield.core.data.startup.DefaultAppInitializer
import kotlinx.coroutines.*
import kotlinx.datetime.LocalDate
import kotlin.test.*

/** Real SQLite trigger/audit transactions; native wrappers own disposable driver/files. */
internal class RiskAlertConsentRecipeChecks(private val driver:SQLiteDriver,private val path:String) {
    private var now=200L;private var version="model-v1";private var present=true
    private var afterUpdate:(()->Unit)?=null
    private val type=DiseaseRiskModelType.DOWNY_MILDEW_SECONDARY
    private val clock=object:AppClock {override fun nowMillis()=now;override fun today(timeZoneId:String)=LocalDate(2026,12,17)}
    private val model=object:DiseaseRiskModel {
        override val modelType=type;override val modelVersion get()=version
        override fun evaluate(input:DiseaseRiskInput,previousState:DiseaseRiskModelState?,calculatedAt:Long):DiseaseRiskModelEvaluation=error("No model evaluation during reconciliation")
    }
    private val tx=object:RiskSnapshotTransactions {
        override suspend fun <T> read(block:suspend(RiskAlertJournalSql)->T):T=error("Needs immediate writer")
        override suspend fun <T> write(block:suspend(RiskAlertJournalSql)->T):T=driver.open(path).use {c ->
            c.execSQL("PRAGMA foreign_keys=ON");c.execSQL("BEGIN IMMEDIATE")
            val sql=object:RiskAlertJournalSql {
                override suspend fun <R> statement(sql:String,block:(SQLiteStatement)->R):R {
                    val result=c.prepare(sql).use(block)
                    if(sql.startsWith("UPDATE risk_alert_consent SET revision=")) afterUpdate?.invoke()
                    return result
                }
            }
            try {val value=block(sql);currentCoroutineContext().ensureActive();c.execSQL("COMMIT");value}
            catch(e:Throwable) {try {c.execSQL("ROLLBACK")} catch(r:Throwable){e.addSuppressed(r)};throw e}
        }
    }
    private fun service()=RiskAlertConsentRecipeReconcilerImpl(tx,DiseaseRiskModelRegistry(if(present)listOf(model) else emptyList()),clock)
    fun initialize() {RiskAlertConsentChecks(driver,path).initialize()}
    private fun mutate(sql:String)=driver.open(path).use {it.execSQL(sql)}
    private fun count(table:String,where:String="1")=driver.open(path).use {c ->c.prepare("SELECT count(*) FROM $table WHERE $where").use {check(it.step());it.getLong(0)}}
    private suspend fun grant(owner:Long=1,enabled:Boolean=true,policy:String=RiskAlertConsentPolicy.VERSION) {
        if(owner==9L) {
            mutate("INSERT INTO vineyard VALUES(20,9,40,20,'UTC',0)");mutate("INSERT INTO block VALUES(30,20)")
            mutate("INSERT INTO disease_risk_monitoring_configuration VALUES(20,30,4,'DOWNY_MILDEW_SECONDARY','2026-12-01',1)")
        }
        tx.write {sql ->
            val scope=RiskAlertConsentScope(owner,if(owner==1L)2 else 20,if(owner==1L)3 else 30,4,type,version,LocalDate(2026,12,1))
            RiskAlertConsentStore().decide(sql,scope,owner,0,enabled,100)
            if(policy!=RiskAlertConsentPolicy.VERSION) {
                sql.execute("UPDATE risk_alert_consent SET policy_version=? WHERE owner_id=?",policy,owner)
                sql.execute("UPDATE risk_alert_consent_audit SET policy_version=? WHERE owner_id=?",policy,owner)
            }
        }
    }
    private fun assertOff(revision:Long=2)=driver.open(path).use {c ->c.prepare("SELECT revision,enabled,updated_by,updated_at,last_action,model_version FROM risk_alert_consent WHERE owner_id=1").use {s ->
        assertTrue(s.step());assertEquals(revision,s.getLong(0));assertEquals(0L,s.getLong(1));assertTrue(s.isNull(2));assertEquals(now,s.getLong(3));assertEquals("MODEL_CHANGED",s.getText(4));assertEquals("model-v1",s.getText(5));assertFalse(s.step())
    }}
    suspend fun emptyDatabaseDoesNotInventDecisions() {assertEquals(0L,service().reconcile());assertEquals(0L,count("risk_alert_consent_audit"))}
    suspend fun matchingGrantStaysEnabledWithoutAudit() {grant();assertEquals(0L,service().reconcile());assertEquals(1L,count("risk_alert_consent","enabled=1"));assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun versionChangePersistsSystemRevocation() {grant();version="model-v2";assertEquals(1L,service().reconcile());assertOff();assertEquals(1L,count("risk_alert_consent_audit","actor_id IS NULL AND action='MODEL_CHANGED'"))}
    suspend fun versionRevertCannotReviveGrant() {grant();version="model-v2";service().reconcile();version="model-v1";assertEquals(0L,service().reconcile());assertOff();assertEquals(2L,count("risk_alert_consent_audit"))}
    suspend fun obsoletePolicyRevokesWithoutRewritingOriginPolicy() {grant(policy="older-policy");assertEquals(1L,service().reconcile());assertOff();assertEquals(1L,count("risk_alert_consent","policy_version='older-policy'"))}
    suspend fun removedModelRevokesGrant() {grant();present=false;assertEquals(1L,service().reconcile());assertOff()}
    suspend fun returningModelCannotReviveGrant() {grant();present=false;service().reconcile();present=true;assertEquals(0L,service().reconcile());assertOff()}
    suspend fun versionComparisonIsCaseSensitive() {grant();version="MODEL-V1";assertEquals(1L,service().reconcile());assertOff()}
    suspend fun matchingUnicodeVersionIsNotChanged() {version="model-🌿";grant();assertEquals(0L,service().reconcile());assertEquals(1L,count("risk_alert_consent","enabled=1"))}
    suspend fun repeatedReconciliationDoesNotAddAudit() {grant();version="model-v2";val s=service();assertEquals(1L,s.reconcile());repeat(3){assertEquals(0L,s.reconcile())};assertEquals(2L,count("risk_alert_consent_audit"))}
    suspend fun explicitOffIsNotRelabelledAsSystemAction() {grant(enabled=false);version="model-v2";assertEquals(0L,service().reconcile());assertEquals(1L,count("risk_alert_consent_audit","actor_id=1 AND action='USER_DECISION'"))}
    suspend fun systemStartupCoversAllOwners() {grant();grant(9);version="model-v2";assertEquals(2L,service().reconcile());assertEquals(0L,count("risk_alert_consent","enabled=1"));assertEquals(4L,count("risk_alert_consent_audit"))}
    suspend fun ownedOperationReconcilesOnlyItsOwner() {grant();grant(9);version="model-v2";assertEquals(1L,tx.write {service().reconcile(it,1)});assertOff();assertEquals(1L,count("risk_alert_consent","owner_id=9 AND enabled=1"))}
    suspend fun auditFailureRollsBackEveryOwner() {grant();grant(9);version="model-v2";mutate("CREATE TRIGGER reject_system BEFORE INSERT ON risk_alert_consent_audit WHEN NEW.actor_id IS NULL AND NEW.owner_id=9 BEGIN SELECT RAISE(ABORT,'controlled'); END");assertFails {service().reconcile()};assertEquals(2L,count("risk_alert_consent","enabled=1 AND revision=1"));assertEquals(2L,count("risk_alert_consent_audit"))}
    suspend fun failureAfterUpdateRollsBackRevocationAndAudit() {grant();version="model-v2";afterUpdate={error("controlled")};assertFailsWith<IllegalStateException>{service().reconcile()};assertEquals(1L,count("risk_alert_consent","enabled=1 AND revision=1"));assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun cancellationAfterUpdateRollsBackAndPropagates() {grant();version="model-v2";afterUpdate={throw CancellationException("controlled")};assertFailsWith<CancellationException>{service().reconcile()};assertEquals(1L,count("risk_alert_consent","enabled=1"));assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun invalidClockCannotWrite() {grant();version="model-v2";now=-1;assertFailsWith<IllegalStateException>{service().reconcile()};assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun invalidRegistryRecipeFailsBeforeChangingGrants() {grant();version=" ";assertFailsWith<IllegalArgumentException>{service().reconcile()};assertEquals(1L,count("risk_alert_consent","enabled=1"))}
    suspend fun revisionExhaustionCannotPartiallyRevoke() {grant();mutate("UPDATE risk_alert_consent SET revision=9223372036854775807");version="model-v2";assertFails{service().reconcile()};assertEquals(1L,count("risk_alert_consent","enabled=1"));assertEquals(1L,count("risk_alert_consent_audit"))}
    suspend fun archiveKeepsOriginalRecipeAndSystemActor() {grant();version="model-v2";service().reconcile();val capsules=tx.write {captureRiskConsentHistory(it,1,10,1_000_000)};val body=capsules.single().body;assertTrue(body.contains("model-v1"));assertTrue(body.contains("MODEL_CHANGED"));assertTrue(body.contains("null"));assertEquals(2L,capsules.single().origin.revision)}
    suspend fun startupFailureRetriesBeforeSeedingAndCachesOnlySuccess() {grant();version="model-v2";val events=mutableListOf<String>();val initializer=DefaultAppInitializer {events+="database";service().reconcile();events+="seed"};afterUpdate={error("controlled")};assertFailsWith<IllegalStateException>{initializer.ensureInitialized()};assertEquals(listOf("database"),events);afterUpdate=null;initializer.ensureInitialized();initializer.ensureInitialized();assertEquals(listOf("database","database","seed"),events);assertEquals(2L,count("risk_alert_consent_audit"))}
}

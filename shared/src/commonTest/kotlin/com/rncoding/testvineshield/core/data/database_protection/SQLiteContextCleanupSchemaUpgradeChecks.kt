package com.rncoding.testvineshield.core.data.database_protection

import androidx.sqlite.*
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertHistoryArchiveSchema
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertJournalSchema
import kotlinx.coroutines.*
import kotlin.test.*

/** Platform-owned disposable files only; no @Test or native initializer in host commonTest. */
internal class SQLiteContextCleanupSchemaUpgradeChecks(private val driver: SQLiteDriver, private val path: String) {
    private val sourceIdentity = "11111111111111111111111111111111"
    private val targetIdentity = "22222222222222222222222222222222"
    private val ddl get() = com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertConsentSchema.statements + com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertConsentRevocationSchema.statements + com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertAttemptSchema.statements + com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskInputFailureSchema.statements
    private fun open(): SQLiteConnection = driver.open(path).also {
        it.execSQL("PRAGMA foreign_keys=ON"); it.execSQL("PRAGMA synchronous=FULL")
    }
    fun initialize() = open().use { c ->
        c.execSQL("PRAGMA journal_mode=WAL")
        listOf(
            "CREATE TABLE user(user_id INTEGER PRIMARY KEY AUTOINCREMENT,credential BLOB NOT NULL,label TEXT NOT NULL,optional TEXT)",
            "CREATE UNIQUE INDEX index_user_label ON user(label)",
            "CREATE TABLE security_settings(user_id INTEGER PRIMARY KEY,payload BLOB NOT NULL)",
            "CREATE TABLE vineyard(vineyard_id INTEGER PRIMARY KEY,user_id INTEGER NOT NULL,latitude REAL,longitude REAL,time_zone TEXT,elevation REAL)",
            "CREATE TABLE block(block_id INTEGER PRIMARY KEY,vineyard_id INTEGER NOT NULL)",
            "CREATE TABLE disease(disease_id INTEGER PRIMARY KEY,code TEXT,is_predefined INTEGER,workspace_id INTEGER)",
            "CREATE TABLE disease_risk_evaluation(evaluation_id INTEGER PRIMARY KEY AUTOINCREMENT,payload BLOB)",
            "CREATE TABLE disease_risk_monitoring_configuration(vineyard_id INTEGER NOT NULL,block_id INTEGER NOT NULL,disease_id INTEGER NOT NULL,model_type TEXT NOT NULL,monitoring_start_date TEXT NOT NULL,enabled INTEGER NOT NULL,PRIMARY KEY(vineyard_id,block_id,disease_id,model_type))",
            "CREATE TABLE workspace(workspace_id INTEGER PRIMARY KEY,owner_user_id INTEGER)",
            "CREATE TABLE disease_risk_model_state(vineyard_id INTEGER,block_id INTEGER,disease_id INTEGER,model_type TEXT,model_version TEXT)",
            "CREATE TABLE room_master_table(id INTEGER PRIMARY KEY,identity_hash TEXT)",
            "INSERT INTO room_master_table VALUES(42,'$sourceIdentity')",
            "INSERT INTO user VALUES(1,X'0001FF','Unicode α',NULL),(99,X'8000','second','kept')",
            "INSERT INTO security_settings VALUES(1,X'00FF'),(99,X'010080')",
            "INSERT INTO vineyard(vineyard_id,user_id) VALUES(2,1)", "INSERT INTO block VALUES(3,2)", "INSERT INTO disease(disease_id) VALUES(4)",
            "INSERT INTO disease_risk_evaluation VALUES(88,X'00FF')", "DELETE FROM disease_risk_evaluation",
            "INSERT INTO disease_risk_monitoring_configuration VALUES(2,3,4,'DOWNY_MILDEW_SECONDARY','2026-12-01',1)",
            "PRAGMA user_version=16"
        ).forEach(c::execSQL)
        (RiskAlertJournalSchema.statements+RiskAlertHistoryArchiveSchema.statements).forEach(c::execSQL)
        c.execSQL(com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskContextCleanupTrigger.legacyCreateStatement)
        c.execSQL("INSERT INTO risk_alert_archive VALUES(7,2,3,4,887,'retained-journal',123,'opaque-existing-history')")
        c.prepare("UPDATE user SET label=?1 WHERE user_id=99").use { it.bindText(1,"before\u0000after 🌿");check(!it.step()) }
    }
    // Synthetic identity/reduced schema, never presented as generated Room20 qualification.
    private fun canonical(): SourceSchemaSnapshot = open().use { c ->
        c.execSQL("BEGIN IMMEDIATE")
        try {
            ddl.forEach(c::execSQL)
            com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskContextCleanupTrigger.replacementStatements.forEach(c::execSQL)
            c.execSQL("UPDATE room_master_table SET identity_hash='$targetIdentity' WHERE id=42")
            c.execSQL("PRAGMA user_version=20")
            sourceSchemaSnapshot(c)
        } finally { c.execSQL("ROLLBACK") }
    }
    suspend fun fifteenUpgradesDirectlyToGeneratedTarget() {
        val target=canonical()
        open().use { c ->
            c.execSQL("DELETE FROM risk_alert_archive")
            listOf("risk_alert_archive","risk_alert_audit","risk_alert_episode","risk_alert_receipt","risk_alert_stream").forEach { c.execSQL("DROP TABLE $it") }
            c.execSQL("PRAGMA user_version=15")
        }
        val before=snapshot()
        for(boundary in RiskAlertJournalSchema.statements+RiskAlertHistoryArchiveSchema.statements) {
            open().use { c ->
                val wrapped=intercept(c,{it==boundary},true) { error("injected journal DDL failure") }
                assertFailsWith<IllegalStateException> { SQLiteContextCleanupSchemaUpgrade().upgrade(wrapped,target) }
            }
            assertEquals(before,snapshot())
        }
        assertEquals(ContextCleanupSchemaUpgradeOutcome.Upgraded,upgrade(target))
        assertEquals(target,snapshot())
        assertEquals(ContextCleanupSchemaUpgradeOutcome.AlreadyCurrent,upgrade(target))
    }
    private fun oldRows(): List<List<String?>> = open().use { c ->
        buildList {
            for ((table, columns) in listOf("user" to listOf("user_id","credential","label","optional"),
                "security_settings" to listOf("user_id","payload"), "vineyard" to listOf("vineyard_id","user_id"),
                "block" to listOf("block_id","vineyard_id"), "disease" to listOf("disease_id"),
                "disease_risk_evaluation" to listOf("evaluation_id","payload"),
                "disease_risk_monitoring_configuration" to listOf("vineyard_id","block_id","disease_id","model_type","monitoring_start_date","enabled"),
                "risk_alert_archive" to listOf("archive_id","vineyard_id","block_id","disease_id","source_owner_id","source_stream_key","captured_at","journal_payload"),
                "sqlite_sequence" to listOf("name","seq"))) {
                val select=columns.joinToString(",") { "typeof($it),hex(CAST($it AS BLOB))" }
                c.prepare("SELECT $select FROM $table ORDER BY 1 COLLATE BINARY").use { s ->
                    while(s.step()) add(listOf(table)+List(s.getColumnCount()) { if(s.isNull(it)) null else s.getText(it) })
                }
            }
        }
    }
    private fun snapshot()=open().use(::sourceSchemaSnapshot)
    private suspend fun upgrade(target: SourceSchemaSnapshot=canonical()): ContextCleanupSchemaUpgradeOutcome = open().use {
        SQLiteContextCleanupSchemaUpgrade().upgrade(it,target)
    }
    private fun intercept(c: SQLiteConnection, match: (String)->Boolean, after: Boolean, action: ()->Unit): SQLiteConnection =
        object : SQLiteConnection by c {
            override fun prepare(sql: String): SQLiteStatement {
                if(match(sql) && !after) action()
                val real=c.prepare(sql)
                return object : SQLiteStatement by real {
                    override fun step(): Boolean {
                        val result=real.step();if(match(sql) && after) action();return result
                    }
                }
            }
        }
    suspend fun successfulUpgradePreservesAllOldBytesAndSequences() {
        val before=oldRows();val target=canonical()
        assertEquals(ContextCleanupSchemaUpgradeOutcome.Upgraded,upgrade(target))
        assertEquals(target,snapshot());assertEquals(before,oldRows())
    }
    suspend fun currentSchemaRetryPreservesConsentAndAudit() {
        val target=canonical();upgrade(target)
        open().use {c ->
            c.execSQL("INSERT INTO risk_alert_consent VALUES(1,2,3,4,'DOWNY_MILDEW_SECONDARY',1,1,'2026-12-01','model-v1','risk-alert-consent-v1',1,100,'USER_DECISION')")
            c.execSQL("INSERT INTO risk_alert_consent_audit VALUES(1,2,3,4,'DOWNY_MILDEW_SECONDARY',1,1,'2026-12-01','model-v1','risk-alert-consent-v1',1,100,'USER_DECISION')")
        }
        assertEquals(ContextCleanupSchemaUpgradeOutcome.AlreadyCurrent,upgrade(target))
        open().use {c -> for(table in listOf("risk_alert_consent","risk_alert_consent_audit")) c.prepare("SELECT enabled,revision FROM $table").use {
            assertTrue(it.step());assertEquals(1L,it.getLong(0));assertEquals(1L,it.getLong(1));assertFalse(it.step())
        }}
    }
    suspend fun everyDdlAndIdentityBoundaryRollsBack() {
        val target=canonical();val schema=snapshot();val rows=oldRows()
        val boundaries=ddl+com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskContextCleanupTrigger.replacementStatements+listOf("UPDATE room_master_table", "PRAGMA user_version=20", "COMMIT")
        for (boundary in boundaries) for (after in listOf(false,true)) {
            if(boundary=="COMMIT" && after) continue // separate uncertain-outcome test
            val failure=IllegalStateException("injected boundary")
            open().use { c ->
                val wrapped=intercept(c,{ it.startsWith(boundary) },after) { throw failure }
                val actual=assertFailsWith<IllegalStateException> { SQLiteContextCleanupSchemaUpgrade().upgrade(wrapped,target) }
                assertSame(failure,actual)
            }
            assertEquals(schema,snapshot(),boundary);assertEquals(rows,oldRows(),boundary)
        }
        assertEquals(ContextCleanupSchemaUpgradeOutcome.Upgraded,upgrade(target));assertEquals(rows,oldRows())
    }
    suspend fun cancellationAfterIdentityWriteRollsBack() {
        val target=canonical();val schema=snapshot();val rows=oldRows()
        assertFailsWith<CancellationException> {
            withContext(Job()) {
                val job=currentCoroutineContext().job
                open().use { c ->
                    SQLiteContextCleanupSchemaUpgrade().upgrade(intercept(c,{ it.startsWith("UPDATE room_master_table") },true) {
                        job.cancel(CancellationException("controlled cancellation"))
                    },target)
                }
            }
        }
        assertEquals(schema,snapshot());assertEquals(rows,oldRows())
    }
    suspend fun targetMetadataMismatchRollsBack() {
        val target=canonical();val t=target.tables.getValue("risk_alert_consent")
        val wrong=target.copy(tables=target.tables+("risk_alert_consent" to t.copy(indices=emptyMap())))
        val schema=snapshot();val rows=oldRows()
        assertFailsWith<IllegalStateException> { upgrade(wrong) }
        assertEquals(schema,snapshot());assertEquals(rows,oldRows())
    }
    private suspend fun rejectSourceChange(sql: String) {
        val target=canonical();open().use { it.execSQL(sql) }
        val schema=snapshot();val rows=oldRows()
        assertFailsWith<IllegalStateException> { upgrade(target) }
        assertEquals(schema,snapshot());assertEquals(rows,oldRows())
    }
    suspend fun extraTableRejected()=rejectSourceChange("CREATE TABLE unexpected(id INTEGER)")
    suspend fun missingIndexRejected()=rejectSourceChange("DROP INDEX index_user_label")
    suspend fun changedColumnRejected()=rejectSourceChange("ALTER TABLE user ADD COLUMN unreviewed TEXT")
    suspend fun unexpectedTriggerRejected()=rejectSourceChange("CREATE TRIGGER unexpected AFTER UPDATE ON room_master_table BEGIN DELETE FROM user; END")
    suspend fun partialConsentRejected()=rejectSourceChange(ddl.first())
    suspend fun unsupportedVersionRejected()=rejectSourceChange("PRAGMA user_version=14")
    suspend fun malformedIdentityRejected()=rejectSourceChange("UPDATE room_master_table SET identity_hash='wrong' WHERE id=42")
    suspend fun extraIdentityRowRejected()=rejectSourceChange("INSERT INTO room_master_table VALUES(43,'11111111111111111111111111111111')")
    suspend fun alreadyCurrentWrongIdentityRejected() {
        val target=canonical();upgrade(target)
        open().use { it.execSQL("UPDATE room_master_table SET identity_hash='$sourceIdentity'") }
        val schema=snapshot()
        assertFailsWith<IllegalStateException> { upgrade(target) };assertEquals(schema,snapshot())
    }
    suspend fun foreignKeyViolationRejected() {
        val target=canonical()
        open().use { c ->
            c.execSQL("PRAGMA foreign_keys=OFF")
            c.execSQL("CREATE TABLE broken(id INTEGER REFERENCES user(user_id))")
            c.execSQL("INSERT INTO broken VALUES(444)")
        }
        // Target includes this preexisting table: integrity is a separate, required gate.
        val actual=snapshot()
        val withBroken=target.copy(tables=target.tables+("broken" to actual.tables.getValue("broken")))
        assertFailsWith<IllegalStateException> { upgrade(withBroken) };assertEquals(actual,snapshot())
    }
    suspend fun existingTransactionNotRolledBackByUpgrade() {
        val target=canonical()
        open().use { c ->
            c.execSQL("BEGIN IMMEDIATE");c.execSQL("UPDATE user SET credential=X'7788' WHERE user_id=1")
            assertFails { SQLiteContextCleanupSchemaUpgrade().upgrade(c,target) }
            // BEGIN failed before ownership: caller's transaction is still alive.
            c.execSQL("ROLLBACK")
        }
        assertEquals(16L,snapshot().version)
    }
    suspend fun writablePolicyRequired() {
        val target=canonical();val schema=snapshot()
        for(sql in listOf("PRAGMA foreign_keys=OFF","PRAGMA synchronous=NORMAL","PRAGMA query_only=ON","PRAGMA journal_mode=OFF")) {
            open().use { c -> c.execSQL(sql);assertFailsWith<IllegalStateException> { SQLiteContextCleanupSchemaUpgrade().upgrade(c,target) } }
            assertEquals(schema,snapshot())
        }
    }
    suspend fun temporaryShadowsRejected() {
        val target=canonical();val schema=snapshot()
        open().use { c ->
            c.execSQL("CREATE TEMP TABLE user(user_id INTEGER)")
            assertFailsWith<IllegalStateException> { SQLiteContextCleanupSchemaUpgrade().upgrade(c,target) }
        }
        assertEquals(schema,snapshot())
    }
    suspend fun attachedDatabaseRejected() {
        val target=canonical();val schema=snapshot()
        open().use { c ->
            c.execSQL("ATTACH ':memory:' AS other")
            assertFailsWith<IllegalStateException> { SQLiteContextCleanupSchemaUpgrade().upgrade(c,target) }
        }
        assertEquals(schema,snapshot())
    }
    suspend fun committedButUnreportedReopenDoesNotRepeatMigration() {
        val target=canonical();val rows=oldRows()
        open().use { c ->
            val wrapped=intercept(c,{ it=="COMMIT" },true) { error("controlled lost commit acknowledgement") }
            assertFailsWith<IllegalStateException> { SQLiteContextCleanupSchemaUpgrade().upgrade(wrapped,target) }
        }
        assertEquals(target,snapshot());assertEquals(rows,oldRows())
        assertEquals(ContextCleanupSchemaUpgradeOutcome.AlreadyCurrent,upgrade(target))
    }
    suspend fun rollbackFailureDoesNotReplaceOriginalFailure() {
        val target=canonical();val schema=snapshot()
        val first=CancellationException("original cancellation")
        val rollbackFailure=IllegalStateException("controlled rollback failure")
        open().use { c ->
            val failsRollback=intercept(c,{ it=="ROLLBACK" },false) { throw rollbackFailure }
            val wrapped=intercept(failsRollback,{ it.startsWith("UPDATE room_master_table") },false) { throw first }
            val actual=assertFailsWith<CancellationException> { SQLiteContextCleanupSchemaUpgrade().upgrade(wrapped,target) }
            assertSame(first,actual);assertTrue(actual.suppressedExceptions.contains(rollbackFailure))
            // Caller closes borrowed connection; SQLite rolls back the outstanding transaction.
        }
        assertEquals(schema,snapshot())
    }
    suspend fun seventeenUpgradePreservesExistingConsent() {
        val target=canonical()
        open().use {c ->
            (com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertConsentSchema.statements+com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertConsentRevocationSchema.statements).forEach(c::execSQL)
            c.execSQL("INSERT INTO risk_alert_consent VALUES(1,2,3,4,'DOWNY_MILDEW_SECONDARY',1,1,'2026-12-01','model-v1','risk-alert-consent-v1',1,100,'USER_DECISION')")
            c.execSQL("INSERT INTO risk_alert_consent_audit VALUES(1,2,3,4,'DOWNY_MILDEW_SECONDARY',1,1,'2026-12-01','model-v1','risk-alert-consent-v1',1,100,'USER_DECISION')")
            c.execSQL("PRAGMA user_version=17")
        }
        assertEquals(ContextCleanupSchemaUpgradeOutcome.Upgraded,upgrade(target));assertEquals(target,snapshot())
        open().use {c ->c.prepare("SELECT revision,enabled,updated_by,updated_at FROM risk_alert_consent").use {assertTrue(it.step());assertEquals(1L,it.getLong(0));assertEquals(1L,it.getLong(1));assertEquals(1L,it.getLong(2));assertEquals(100L,it.getLong(3));assertFalse(it.step())};c.prepare("SELECT count(*) FROM risk_alert_consent_audit").use {assertTrue(it.step());assertEquals(1L,it.getLong(0))}}
    }
    suspend fun eighteenUpgradesWithoutChangingOldRows() {
        val target=canonical()
        open().use {c -> ddl.filterNot {it.contains("risk_input_failure")}.forEach(c::execSQL);c.execSQL("PRAGMA user_version=18")}
        open().use {c -> c.execSQL("INSERT INTO risk_alert_attempt VALUES('00000000-0000-0000-0000-000000000001',1,2,3,4,'DOWNY_MILDEW_SECONDARY','old-model','old-policy',1,102,101,0,100,'opaque-input','opaque-source',NULL,NULL,1,'CAPTURED',NULL,NULL)")}
        fun oldAttempt()=open().use {c ->c.prepare("SELECT input_snapshot,source_snapshot,model_version,policy_version,revision,outcome FROM risk_alert_attempt").use {check(it.step());List(6){i ->it.getText(i)}}}
        val attempt=oldAttempt();val before=oldRows();assertEquals(ContextCleanupSchemaUpgradeOutcome.Upgraded,upgrade(target));assertEquals(before,oldRows());assertEquals(attempt,oldAttempt());assertEquals(target,snapshot())
    }


    suspend fun nineteenUpgradesWithoutChangingOldRows() {
        val target=canonical()
        open().use {c ->ddl.forEach(c::execSQL);c.execSQL("PRAGMA user_version=19")}
        val before=oldRows();assertTrue(proofAccepts(target))
        assertEquals(ContextCleanupSchemaUpgradeOutcome.Upgraded,upgrade(target));assertEquals(target,snapshot());assertEquals(before,oldRows())
    }
    private suspend fun proofAccepts(target:SourceSchemaSnapshot)=open().use {SQLiteSourceSchemaProof {target}.verify(it)}
    suspend fun nineteenNewTriggerIsNotAcceptedAsReviewedOldSchema() {
        val target=canonical();open().use {c ->ddl.forEach(c::execSQL);com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskContextCleanupTrigger.replacementStatements.forEach(c::execSQL);c.execSQL("PRAGMA user_version=19")}
        val before=snapshot();assertFalse(proofAccepts(target));assertFails {upgrade(target)};assertEquals(before,snapshot())
    }
    suspend fun oldSchemaMissingCleanupTriggerIsRejected() {
        val target=canonical();open().use {it.execSQL("DROP TRIGGER weather_source_change")};val before=snapshot();assertFalse(proofAccepts(target));assertFails {upgrade(target)};assertEquals(before,snapshot())
    }
    suspend fun oldSchemaChangedCleanupTriggerIsRejected() {
        val target=canonical();open().use {c ->c.execSQL("DROP TRIGGER weather_source_change");c.execSQL("CREATE TRIGGER weather_source_change AFTER UPDATE ON vineyard BEGIN SELECT 1; END")};val before=snapshot();assertFalse(proofAccepts(target));assertFails {upgrade(target)};assertEquals(before,snapshot())
    }
    suspend fun currentSchemaLegacyTriggerIsRejected() {
        val target=canonical();upgrade(target);open().use {c ->c.execSQL("DROP TRIGGER weather_source_change");c.execSQL(com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskContextCleanupTrigger.legacyCreateStatement)};val before=snapshot();assertFalse(proofAccepts(target));assertFails {upgrade(target)};assertEquals(before,snapshot())
    }
    suspend fun canonicalTargetMustContainExactPreservingTrigger() {
        val target=canonical();val before=snapshot();val changed=target.copy(triggers=target.triggers.filterNot {it.firstOrNull()=="weather_source_change"});assertFails {upgrade(changed)};assertEquals(before,snapshot())
    }
    suspend fun sourceProofSupportsReviewedVersionsAndCurrent() {
        val target=canonical();assertTrue(proofAccepts(target));upgrade(target);assertTrue(proofAccepts(target));assertEquals(ContextCleanupSchemaUpgradeOutcome.AlreadyCurrent,upgrade(target))
    }
    suspend fun migration19To20RejectsUnexpectedOldTrigger() {
        open().use {c ->c.execSQL("DROP TRIGGER weather_source_change");c.execSQL("CREATE TRIGGER weather_source_change AFTER UPDATE ON vineyard BEGIN SELECT 1; END");c.execSQL("BEGIN IMMEDIATE");try {assertFails {com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_19_20.migrate(c)}} finally {c.execSQL("ROLLBACK")}}
    }
    suspend fun migration19To20MatchesProtectedReplacement() {
        val target=canonical();open().use {c ->ddl.forEach(c::execSQL);c.execSQL("BEGIN IMMEDIATE");try {com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_19_20.migrate(c);c.execSQL("UPDATE room_master_table SET identity_hash='$targetIdentity' WHERE id=42");c.execSQL("PRAGMA user_version=20");assertEquals(target,sourceSchemaSnapshot(c));c.execSQL("COMMIT")} catch(t:Throwable){c.execSQL("ROLLBACK");throw t}}
    }

}

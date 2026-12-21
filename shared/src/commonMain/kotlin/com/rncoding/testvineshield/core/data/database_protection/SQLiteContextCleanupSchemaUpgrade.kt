package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertJournalSchema
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertHistoryArchiveSchema
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertAttemptSchema
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskInputFailureSchema
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertConsentRevocationSchema
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertConsentSchema
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class ContextCleanupSchemaUpgradeOutcome { Upgraded, AlreadyCurrent }

/**
 * Live target20 upgrade kernel; additive15..18 plus exact19 trigger replacement. Caller must hold the retained
 * protection root lock, close every Room pool, and supply one dedicated keyed no-create connection.
 * Canonical metadata must come from trusted generated Room, never the source/archive being upgraded.
 * Only compiled DDL is executable; no input SQL, migration callback or account-row DML.
 * Caller owns/closes the connection on every outcome, including uncertain COMMIT/rollback failures.
 */
internal class SQLiteContextCleanupSchemaUpgrade {
    suspend fun upgrade(connection: SQLiteConnection, canonical: SourceSchemaSnapshot): ContextCleanupSchemaUpgradeOutcome {
        currentCoroutineContext().ensureActive()
        require(canonical.version == 20L) { "Expected generated target schema20." }
        legacyContextTriggers(canonical)
        require(validIdentity(canonical.identity)) { "Invalid canonical identity." }
        require(canonical.tables.keys.containsAll(ADDED_TABLES)) { "Missing canonical consent tables." }
        require(canonical.triggers.mapNotNull { it.firstOrNull() }.toSet().containsAll(RiskAlertConsentRevocationSchema.names)) { "Missing canonical consent hooks." }
        require(canonical.triggers.none { it.getOrNull(1) == "room_master_table" })
        // Do not change connection policy inside a transaction, or accept shadow/attached objects.
        check(singleLong(connection, "PRAGMA foreign_keys") == 1L) { "Foreign keys must be enabled." }
        check(singleLong(connection, "PRAGMA query_only") == 0L) { "Writable connection required." }
        check(singleLong(connection, "PRAGMA synchronous") >= 2L) { "Durable transaction policy required." }
        connection.prepare("PRAGMA journal_mode").use {
            check(it.step() && it.getText(0).lowercase() in setOf("wal", "delete", "truncate", "persist"))
        }
        connection.prepare("PRAGMA database_list").use { s ->
            while (s.step()) check(s.getText(1) in setOf("main", "temp")) { "Attached databases are unsupported." }
        }
        connection.prepare("SELECT 1 FROM sqlite_temp_schema LIMIT 1").use { check(!it.step()) { "Temporary objects are unsupported." } }
        var transaction = false
        try {
            connection.execSQL("BEGIN IMMEDIATE"); transaction = true
            currentCoroutineContext().ensureActive()
            checkIntegrity(connection)
            val observed = sourceSchemaSnapshot(connection)
            if (observed.version == 20L) {
                check(observed == canonical) { "Current schema differs from canonical target." }
                currentCoroutineContext().ensureActive()
                connection.execSQL("ROLLBACK"); transaction = false
                return ContextCleanupSchemaUpgradeOutcome.AlreadyCurrent
            }
            check(observed.version in 15L..19L) { "Only reviewed schema15/16/17/18/19 can be upgraded." }
            // Old Room identity is not authentication. Exact structural projection is mandatory.
            // The final identity must be the actual generated20 identity, never an invented hash.
            check(validIdentity(observed.identity)) { "Invalid source identity." }
            val added=if(observed.version<17L) ADDED_TABLES else if(observed.version<18L)setOf("risk_alert_attempt","risk_input_failure") else if(observed.version<19L)setOf("risk_input_failure") else emptySet()
            val oldTriggers=legacyContextTriggers(canonical)
            val triggers=if(observed.version<17L) oldTriggers.filterNot {it.firstOrNull() in RiskAlertConsentRevocationSchema.names} else oldTriggers
            check(observed.tables == canonical.tables.filterKeys { it !in added && (observed.version!=15L || it !in JOURNAL_TABLES) } &&
                observed.triggers == triggers && observed.views == canonical.views) {
                "Source schema differs from the reviewed additive projection."
            }
            for (sql in (if(observed.version==15L) RiskAlertJournalSchema.statements+RiskAlertHistoryArchiveSchema.statements else emptyList()) + (if(observed.version<17L) RiskAlertConsentSchema.statements+RiskAlertConsentRevocationSchema.statements else emptyList()) + (if(observed.version<18L) RiskAlertAttemptSchema.statements else emptyList()) + (if(observed.version<19L) RiskInputFailureSchema.statements else emptyList())) {
                currentCoroutineContext().ensureActive()
                connection.execSQL(sql)
            }
            com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskContextCleanupTrigger.replacementStatements.forEach {sql ->
                currentCoroutineContext().ensureActive();connection.execSQL(sql)
            }
            connection.prepare("UPDATE room_master_table SET identity_hash=?1 WHERE id=42").use {
                it.bindText(1, checkNotNull(canonical.identity.single()[1])); check(!it.step())
            }
            check(singleLong(connection, "SELECT changes()") == 1L)
            connection.execSQL("PRAGMA user_version=20")
            checkIntegrity(connection)
            check(sourceSchemaSnapshot(connection) == canonical) { "Upgraded schema differs from generated target." }
            // Existing monitoring does not grant consent. Every newly added table must start empty.
            for (name in added) connection.prepare("SELECT 1 FROM $name LIMIT 1").use { check(!it.step()) }
            currentCoroutineContext().ensureActive()
            connection.execSQL("COMMIT"); transaction = false
            return ContextCleanupSchemaUpgradeOutcome.Upgraded
        } catch (failure: Throwable) {
            if (transaction) try { connection.execSQL("ROLLBACK") }
            catch (rollback: Throwable) { if (rollback !== failure) failure.addSuppressed(rollback) }
            throw failure
        }
    }

    private fun validIdentity(identity: List<List<String?>>): Boolean = identity.size == 1 &&
        identity[0].size == 2 && identity[0][0] == "42" &&
        identity[0][1]?.matches(Regex("[0-9a-f]{32}")) == true

    private fun checkIntegrity(c: SQLiteConnection) {
        c.prepare("PRAGMA integrity_check").use { check(it.step() && it.getText(0) == "ok" && !it.step()) }
        c.prepare("PRAGMA foreign_key_check").use { check(!it.step()) }
    }

    private fun singleLong(c: SQLiteConnection, sql: String): Long = c.prepare(sql).use {
        check(it.step()); val value = it.getLong(0); check(!it.step()); value
    }

    private companion object {
        val JOURNAL_TABLES=setOf("risk_alert_stream","risk_alert_receipt","risk_alert_episode","risk_alert_audit","risk_alert_archive")
        val ADDED_TABLES = setOf("risk_alert_consent", "risk_alert_consent_audit", "risk_alert_attempt", "risk_input_failure")
    }
}

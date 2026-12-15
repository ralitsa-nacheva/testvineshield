package com.rncoding.testvineshield.core.data.database_protection

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertHistoryArchiveSchema
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertJournalSchema
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class AlertJournalUpgradeOutcome { Upgraded, AlreadyCurrent }

/**
 * Additive transaction kernel bound by the native protection session before Room opens. Caller holds the retained
 * protection root lock, close every Room pool, and supply one dedicated keyed no-create connection.
 * Canonical metadata must come from trusted generated Room, never the source/archive being upgraded.
 * Only compiled additive DDL is executable; no input SQL, migration callback or account-row DML.
 * Caller owns/closes the connection on every outcome, including uncertain COMMIT/rollback failures.
 */
internal class SQLiteAlertJournalUpgrade {
    suspend fun upgrade(connection: SQLiteConnection, canonical: SourceSchemaSnapshot): AlertJournalUpgradeOutcome {
        currentCoroutineContext().ensureActive()
        require(canonical.version == 16L) { "Expected generated target schema16." }
        require(validIdentity(canonical.identity)) { "Invalid canonical identity." }
        require(canonical.tables.keys.containsAll(ADDED_TABLES)) { "Missing canonical journal tables." }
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
            if (observed.version == 16L) {
                check(observed == canonical) { "Current schema differs from canonical target." }
                currentCoroutineContext().ensureActive()
                connection.execSQL("ROLLBACK"); transaction = false
                return AlertJournalUpgradeOutcome.AlreadyCurrent
            }
            check(observed.version == 15L) { "Only reviewed schema15 can be upgraded." }
            // Old Room identity is not authentication. Exact structural projection is mandatory.
            // The final identity must be the actual generated16 identity, never an invented hash.
            check(validIdentity(observed.identity)) { "Invalid source identity." }
            check(observed.tables == canonical.tables.filterKeys { it !in ADDED_TABLES } &&
                observed.triggers == canonical.triggers && observed.views == canonical.views) {
                "Source schema differs from the reviewed additive projection."
            }
            for (sql in RiskAlertJournalSchema.statements + RiskAlertHistoryArchiveSchema.statements) {
                currentCoroutineContext().ensureActive()
                connection.execSQL(sql)
            }
            connection.prepare("UPDATE room_master_table SET identity_hash=?1 WHERE id=42").use {
                it.bindText(1, checkNotNull(canonical.identity.single()[1])); check(!it.step())
            }
            check(singleLong(connection, "SELECT changes()") == 1L)
            connection.execSQL("PRAGMA user_version=16")
            checkIntegrity(connection)
            check(sourceSchemaSnapshot(connection) == canonical) { "Upgraded schema differs from generated target." }
            // These are newly created tables, not restored history or operational cursor imports.
            for (name in ADDED_TABLES) connection.prepare("SELECT 1 FROM $name LIMIT 1").use { check(!it.step()) }
            currentCoroutineContext().ensureActive()
            connection.execSQL("COMMIT"); transaction = false
            return AlertJournalUpgradeOutcome.Upgraded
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
        val ADDED_TABLES = setOf("risk_alert_stream", "risk_alert_receipt", "risk_alert_episode", "risk_alert_audit", "risk_alert_archive")
    }
}

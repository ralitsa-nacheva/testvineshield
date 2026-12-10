package com.rncoding.testvineshield.core.data.database_protection

import androidx.sqlite.SQLiteConnection

/**
 * Compares an independently migrated encrypted reference with a possibly already migrated candidate.
 * Caller MUST first prove reference is a complete source copy, migrate reference using the same
 * existing Room migration/callback path and force Room's generated schema validation on BOTH stores.
 * This component does not perform migrations, authorize file deletion or manufacture that proof.
 * Fresh dedicated read-only connections only, after both Room pools have closed under exclusion.
 */
internal class SQLiteMigrationVerifier(private val content: SQLiteContentVerifier = SQLiteContentVerifier()) {
    suspend fun compare(expected: SQLiteConnection, candidate: SQLiteConnection, targetVersion: Int): ContentVerification {
        require(targetVersion > 0)
        fun version(connection: SQLiteConnection): Long? = connection.prepare("PRAGMA user_version").use {
            if (!it.step()) null else it.getLong(0)
        }
        if (version(expected) != targetVersion.toLong() || version(candidate) != targetVersion.toLong())
            return ContentVerification.Invalid
        // Exact Room identity contents, all resulting rows, triggers/indexes and sequences are included.
        return content.compare(expected, candidate)
    }
}

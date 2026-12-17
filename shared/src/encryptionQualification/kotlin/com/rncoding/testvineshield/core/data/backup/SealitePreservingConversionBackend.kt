package com.rncoding.testvineshield.core.data.backup

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.rncoding.testvineshield.core.data.database_protection.ContentVerification
import com.rncoding.testvineshield.core.data.database_protection.SQLiteContentVerifier
import io.github.pasichdev.sealite.Sealite
import io.github.pasichdev.sealite.SealiteDriver
import io.github.pasichdev.sealite.SealiteKey

/** Opt-in native export qualification. Caller excludes writers; no activation/deletion/migration. */
internal class SealitePreservingConversionBackend {
    suspend fun copyAndVerify(source: String, candidate: String, key: SealiteKey) {
        require(source != candidate)
        check(Sealite.check(source, key) == Sealite.CheckResult.NotEncrypted)
        // Read-only preflight never creates a missing source. Full validation follows publication.
        BundledSQLiteDriver().open(source, 1).use { c ->
            c.prepare("PRAGMA integrity_check").use { check(it.step() && it.getText(0) == "ok" && !it.step()) }
            c.prepare("PRAGMA foreign_key_check").use { check(!it.step()) }
        }
        Sealite.encryptPlaintext(source, candidate, key)
        SealiteDriver(key).use { driver -> driver.open(candidate, 1).use { protected ->
            check(query(protected, "PRAGMA cipher_version").isNotBlank())
            check(query(protected, "PRAGMA cipher_status") == "1")
            protected.prepare("PRAGMA cipher_integrity_check").use { check(!it.step()) }
            BundledSQLiteDriver().open(source, 1).use { original ->
                check(SQLiteContentVerifier(4L*1024*1024).compare(original, protected) == ContentVerification.Equal) {
                    "Copy verification failed; preserve both files."
                }
            }
        } }
    }
    private fun query(c: SQLiteConnection, sql: String) = c.prepare(sql).use { check(it.step()); it.getText(0) }
}

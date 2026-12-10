package com.rncoding.testvineshield.core.data.database_protection

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_14_15
import kotlinx.coroutines.*
import kotlin.test.*

class SQLiteContentVerifierTest {
    private suspend fun pair(block: suspend (SQLiteConnection, SQLiteConnection) -> Unit) {
        BundledSQLiteDriver().open(":memory:").use { a -> BundledSQLiteDriver().open(":memory:").use { b -> block(a,b) } }
    }
    private fun seed(c: SQLiteConnection) {
        c.execSQL("CREATE TABLE fixture(id INTEGER PRIMARY KEY AUTOINCREMENT, value, payload BLOB)")
        c.prepare("INSERT INTO fixture(value,payload) VALUES(?,?)").use {
            it.bindText(1,"Лоза 🍇\u0000tail"); it.bindBlob(2,byteArrayOf(0,1,-1)); it.step()
        }
        c.execSQL("INSERT INTO fixture(value) VALUES(NULL)")
        c.execSQL("PRAGMA user_version=15")
    }
    private suspend fun compare(a: SQLiteConnection,b: SQLiteConnection) = SQLiteContentVerifier().compare(a,b)
    @Test fun unicodeNulBlobNullAndSequencesSurvive() = runBlocking { pair { a,b ->
        seed(a); seed(b); assertEquals(ContentVerification.Equal, compare(a,b))
    } }
    @Test fun moreThanTenThousandRowsHaveNoFixtureLimit() = runBlocking { pair { a,b ->
        for (c in listOf(a,b)) {
            seed(c); c.execSQL("BEGIN")
            c.prepare("INSERT INTO fixture(value) VALUES(?)").use { s -> repeat(12000) { s.bindLong(1,it.toLong());s.step();s.reset() } }
            c.execSQL("COMMIT")
        }
        assertEquals(ContentVerification.Equal, compare(a,b))
    } }
    @Test fun sameCountsDoNotHideChangedData() = runBlocking { pair { a,b ->
        seed(a);seed(b);b.execSQL("UPDATE fixture SET value='changed' WHERE id=1")
        assertEquals(ContentVerification.Different,compare(a,b))
    } }
    @Test fun storageTypesAreComparedWithoutStringConversion() = runBlocking { pair { a,b ->
        for(c in listOf(a,b)) { c.execSQL("CREATE TABLE fixture(id INTEGER PRIMARY KEY,value)") }
        a.execSQL("INSERT INTO fixture VALUES(1,1)");b.execSQL("INSERT INTO fixture VALUES(1,1.0)")
        assertEquals(ContentVerification.Different,compare(a,b))
    } }
    @Test fun allAccountCredentialsAndSecurityRowsAreIncluded() = runBlocking { pair { a,b ->
        for(c in listOf(a,b)) {
            c.execSQL("CREATE TABLE user(user_id INTEGER PRIMARY KEY,email TEXT,password_hash TEXT)")
            c.execSQL("CREATE TABLE security_settings(user_id INTEGER PRIMARY KEY,pin TEXT)")
            c.execSQL("INSERT INTO user VALUES(1,'first','hash1'),(2,'other','hash2')")
            c.execSQL("INSERT INTO security_settings VALUES(1,NULL),(2,'pin2')")
        }
        b.execSQL("UPDATE security_settings SET pin='changed' WHERE user_id=2")
        assertEquals(ContentVerification.Different,compare(a,b))
    } }
    @Test fun distinctMalformedTextBytesCannotCollapseDuringDecoding() = runBlocking { pair { a,b ->
        for(c in listOf(a,b)) c.execSQL("CREATE TABLE fixture(id INTEGER PRIMARY KEY,value TEXT)")
        a.execSQL("INSERT INTO fixture VALUES(1,CAST(X'80' AS TEXT))")
        b.execSQL("INSERT INTO fixture VALUES(1,CAST(X'81' AS TEXT))")
        assertEquals(ContentVerification.Different,compare(a,b))
    } }
    @Test fun physicalInsertionOrderDoesNotMatter() = runBlocking { pair { a,b ->
        for(c in listOf(a,b)) c.execSQL("CREATE TABLE fixture(id INTEGER PRIMARY KEY,value TEXT)")
        a.execSQL("INSERT INTO fixture VALUES(1,'a'),(2,'b')");b.execSQL("INSERT INTO fixture VALUES(2,'b'),(1,'a')")
        assertEquals(ContentVerification.Equal,compare(a,b))
    } }
    @Test fun nullableCompositeKeysAndDuplicateRowsUseTotalOrdering() = runBlocking { pair { a,b ->
        for(c in listOf(a,b)) c.execSQL("CREATE TABLE fixture(k TEXT,v TEXT,PRIMARY KEY(k,v))")
        a.execSQL("INSERT INTO fixture VALUES(NULL,'b'),(NULL,'a'),(NULL,'a')")
        b.execSQL("INSERT INTO fixture VALUES(NULL,'a'),(NULL,'b'),(NULL,'a')")
        assertEquals(ContentVerification.Equal,compare(a,b))
    } }
    @Test fun binaryOrderingOverridesDeclaredNoCaseCollation() = runBlocking { pair { a,b ->
        for(c in listOf(a,b)) c.execSQL("CREATE TABLE fixture(v TEXT COLLATE NOCASE)")
        a.execSQL("INSERT INTO fixture VALUES('a'),('A')"); b.execSQL("INSERT INTO fixture VALUES('A'),('a')")
        assertEquals(ContentVerification.Equal,compare(a,b))
    } }
    @Test fun duplicateMultiplicityIsCompared() = runBlocking { pair { a,b ->
        for(c in listOf(a,b)) c.execSQL("CREATE TABLE fixture(v)")
        a.execSQL("INSERT INTO fixture VALUES(1),(1),(2)");b.execSQL("INSERT INTO fixture VALUES(1),(2),(2)")
        assertEquals(ContentVerification.Different,compare(a,b))
    } }
    @Test fun indexDifferenceIsDetected() = runBlocking { pair { a,b ->
        seed(a);seed(b);b.execSQL("CREATE INDEX fixture_value ON fixture(value)")
        assertEquals(ContentVerification.Different,compare(a,b))
    } }
    @Test fun triggerDifferenceIsDetected() = runBlocking { pair { a,b ->
        seed(a);seed(b);b.execSQL("CREATE TRIGGER protected BEFORE DELETE ON fixture BEGIN SELECT RAISE(ABORT,'protected');END")
        assertEquals(ContentVerification.Different,compare(a,b))
    } }
    @Test fun versionDifferenceIsDetected() = runBlocking { pair { a,b ->
        seed(a);seed(b);b.execSQL("PRAGMA user_version=14")
        assertEquals(ContentVerification.Different,compare(a,b))
    } }
    @Test fun applicationIdDifferenceIsDetected() = runBlocking { pair { a,b ->
        seed(a);seed(b);b.execSQL("PRAGMA application_id=42")
        assertEquals(ContentVerification.Different,compare(a,b))
    } }
    @Test fun sequenceDifferenceIsDetectedEvenWithSameRows() = runBlocking { pair { a,b ->
        seed(a);seed(b);b.execSQL("UPDATE sqlite_sequence SET seq=100")
        assertEquals(ContentVerification.Different,compare(a,b))
    } }
    @Test fun foreignKeyViolationIsInvalidEvenWhenBothCopiesMatch() = runBlocking { pair { a,b ->
        for(c in listOf(a,b)) {
            c.execSQL("PRAGMA foreign_keys=OFF")
            c.execSQL("CREATE TABLE parent(id INTEGER PRIMARY KEY)")
            c.execSQL("CREATE TABLE child(id INTEGER PRIMARY KEY,parent_id INTEGER REFERENCES parent(id))")
            c.execSQL("INSERT INTO child VALUES(1,99)")
        }
        assertEquals(ContentVerification.Invalid,compare(a,b))
    } }
    @Test fun oversizedNulTextIsRejectedBeforeGettingWholeValue() = runBlocking { pair { a,b ->
        for(c in listOf(a,b)) {
            seed(c);c.prepare("UPDATE fixture SET value=? WHERE id=1").use { it.bindText(1,"\u0000"+"a".repeat(200));it.step() }
        }
        assertEquals(ContentVerification.Unsupported,SQLiteContentVerifier(100).compare(a,b))
    } }
    @Test fun oversizedBlobIsRejectedBeforeGettingWholeValue() = runBlocking { pair { a,b ->
        for(c in listOf(a,b)) { seed(c);c.execSQL("UPDATE fixture SET payload=zeroblob(201) WHERE id=1") }
        assertEquals(ContentVerification.Unsupported,SQLiteContentVerifier(100).compare(a,b))
    } }
    @Test fun generatedColumnsFailClosed() = runBlocking { pair { a,b ->
        for(c in listOf(a,b)) c.execSQL("CREATE TABLE fixture(id INTEGER PRIMARY KEY,v TEXT GENERATED ALWAYS AS (id))")
        assertEquals(ContentVerification.Unsupported,compare(a,b))
    } }
    @Test fun differentResultReleasesBothReadTransactions() = runBlocking { pair { a,b ->
        seed(a);seed(b);b.execSQL("UPDATE fixture SET value='different' WHERE id=1")
        assertEquals(ContentVerification.Different,compare(a,b))
        for(c in listOf(a,b)) { c.execSQL("PRAGMA query_only=OFF");c.execSQL("BEGIN IMMEDIATE");c.execSQL("ROLLBACK") }
    } }
    @Test fun cancellationReleasesBothReadTransactions() = runBlocking { pair { a,b ->
        seed(a);seed(b)
        var entered=false
        val job=launch(start=CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().cancel()
            assertFailsWith<CancellationException> { compare(a,b) }
            entered=true
        }
        job.join();assertTrue(entered)
        for(c in listOf(a,b)) { c.execSQL("BEGIN");c.execSQL("ROLLBACK") }
    } }
    @Test fun rollbackFailureDoesNotReplaceCancellationOrSkipOtherRollback() = runBlocking { pair { a,b ->
        seed(a);seed(b)
        val wrapped=object : SQLiteConnection by b {
            override fun prepare(sql: String): androidx.sqlite.SQLiteStatement {
                if(sql == "ROLLBACK") { b.execSQL(sql); error("Simulated post-rollback I/O failure") }
                return b.prepare(sql)
            }
        }
        var entered=false
        val job=launch(start=CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().cancel()
            assertFailsWith<CancellationException> { compare(a,wrapped) }
            entered=true
        }
        job.join();assertTrue(entered)
        for(c in listOf(a,b)) { c.execSQL("BEGIN");c.execSQL("ROLLBACK") }
    } }
    private fun oldSchema(c: SQLiteConnection) {
        c.execSQL("CREATE TABLE disease_occurrence(occurrence_id INTEGER PRIMARY KEY)")
        c.execSQL("CREATE TABLE symptom(symptom_id INTEGER PRIMARY KEY)")
        c.execSQL("INSERT INTO disease_occurrence VALUES(1)");c.execSQL("INSERT INTO symptom VALUES(2)")
        c.execSQL("CREATE TABLE occurrence_symptom_cross_ref(occurrence_id INTEGER NOT NULL,symptom_id INTEGER NOT NULL,observed_at TEXT NOT NULL,severity TEXT NOT NULL,notes TEXT NOT NULL,PRIMARY KEY(occurrence_id,symptom_id))")
        c.execSQL("INSERT INTO occurrence_symptom_cross_ref VALUES(1,2,'2026-12-10','LOW','original')")
        c.execSQL("PRAGMA user_version=14")
    }
    private fun migrate(c: SQLiteConnection) {
        c.execSQL("BEGIN")
        try { MIGRATION_14_15.migrate(c);c.execSQL("PRAGMA user_version=15");c.execSQL("COMMIT") }
        catch(e: Exception) { c.execSQL("ROLLBACK");throw e }
    }
    @Test fun independentActualMigrationMatchesAlreadyMigratedCandidate() = runBlocking { pair { reference,candidate ->
        oldSchema(reference);oldSchema(candidate)
        migrate(candidate) // Represents a previous attempt that committed migration before its Active marker.
        migrate(reference) // Independently replay the real existing migration; do not rerun it on candidate.
        assertEquals(ContentVerification.Equal,SQLiteMigrationVerifier().compare(reference,candidate,15))
    } }
    @Test fun migrationProofRejectsCandidateAtOldVersion() = runBlocking { pair { reference,candidate ->
        oldSchema(reference);oldSchema(candidate);migrate(reference)
        assertEquals(ContentVerification.Invalid,SQLiteMigrationVerifier().compare(reference,candidate,15))
    } }
    @Test fun matchingCurrentVersionsDoNotHideLostMigrationData() = runBlocking { pair { reference,candidate ->
        oldSchema(reference);oldSchema(candidate);migrate(reference);migrate(candidate)
        candidate.execSQL("UPDATE occurrence_symptom_cross_ref SET notes='lost original'")
        assertEquals(ContentVerification.Different,SQLiteMigrationVerifier().compare(reference,candidate,15))
    } }
}

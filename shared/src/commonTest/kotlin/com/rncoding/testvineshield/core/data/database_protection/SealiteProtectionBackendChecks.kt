package com.rncoding.testvineshield.core.data.database_protection

import androidx.room.useReaderConnection
import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.rncoding.testvineshield.core.data.local.database.*
import com.rncoding.testvineshield.core.data.local.database.entities.UserEntity
import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlin.test.*

/** No @Test methods: invoked only by standard Android-device/iOS wrappers, never host JNI tests. */
internal class SealiteProtectionBackendChecks(
    private val storage: ProtectionBackendStorage,
    private val builder: (String)->RoomDatabase.Builder<VineshieldDatabase>
) {
    private fun key(value: Byte=7)=OwnedDatabaseKey(ByteArray(32){value})
    private fun sourceProof()=SQLiteSourceSchemaProof {
        val path=storage.path(ProtectionDatabaseFile.Source)+".canonical-test"
        val db=buildVineshieldDatabase(builder(path))
        try { db.useReaderConnection { it.usePrepared("SELECT count(*) FROM user") { s -> check(s.step()) } } } finally { db.close() }
        BundledSQLiteDriver().open(path,1).use { sourceSchemaSnapshot(it) }
    }
    private fun backend()=SealiteProtectionBackend(storage,roomProtectionAccess(builder))
    suspend fun seedSource(legacy:Boolean=false) {
        val database=buildVineshieldDatabase(builder(storage.path(ProtectionDatabaseFile.Source)))
        try {
            database.userDao().insertUser(UserEntity(email="first@example.invalid",passwordHash="FIRST_HASH",passwordSalt="FIRST_SALT"))
            database.userDao().insertUser(UserEntity(email="second@example.invalid",passwordHash="SECOND_HASH",passwordSalt="SECOND_SALT"))
        } finally { database.close() }
        if(legacy) BundledSQLiteDriver().open(storage.path(ProtectionDatabaseFile.Source)).use { c ->
            c.execSQL("PRAGMA foreign_keys=OFF");c.execSQL("BEGIN")
            restoreLegacyContextTriggerForFixture(c)
            com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertConsentRevocationSchema.names.forEach { c.execSQL("DROP TRIGGER $it") }
            listOf("risk_input_failure","risk_alert_attempt","risk_alert_consent_audit","risk_alert_consent","risk_alert_archive","risk_alert_audit","risk_alert_episode","risk_alert_receipt","risk_alert_stream").forEach { c.execSQL("DROP TABLE $it") }
            try {
                c.execSQL("CREATE TABLE occurrence_symptom_cross_ref_old(occurrence_id INTEGER NOT NULL,symptom_id INTEGER NOT NULL,observed_at TEXT NOT NULL,severity TEXT NOT NULL,notes TEXT NOT NULL,PRIMARY KEY(occurrence_id,symptom_id),FOREIGN KEY(occurrence_id) REFERENCES disease_occurrence(occurrence_id) ON DELETE CASCADE,FOREIGN KEY(symptom_id) REFERENCES symptom(symptom_id) ON DELETE RESTRICT)")
                c.execSQL("INSERT INTO occurrence_symptom_cross_ref_old SELECT * FROM occurrence_symptom_cross_ref")
                c.execSQL("DROP TABLE occurrence_symptom_cross_ref")
                c.execSQL("ALTER TABLE occurrence_symptom_cross_ref_old RENAME TO occurrence_symptom_cross_ref")
                c.execSQL("CREATE INDEX index_occurrence_symptom_cross_ref_symptom_id ON occurrence_symptom_cross_ref(symptom_id)")
                c.execSQL("CREATE INDEX index_occurrence_symptom_cross_ref_occurrence_id_observed_at ON occurrence_symptom_cross_ref(occurrence_id,observed_at)")
                c.execSQL("PRAGMA user_version=14");c.execSQL("COMMIT")
            } catch(e: Exception) { c.execSQL("ROLLBACK");throw e }
        }
    }
    suspend fun activeFifteenUpgradesAndReopensWithoutChangingAccounts() {
        seedSource()
        BundledSQLiteDriver().open(storage.path(ProtectionDatabaseFile.Source)).use { c ->
            c.execSQL("PRAGMA foreign_keys=OFF");c.execSQL("BEGIN IMMEDIATE")
            restoreLegacyContextTriggerForFixture(c)
            com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertConsentRevocationSchema.names.forEach { c.execSQL("DROP TRIGGER $it") }
            listOf("risk_input_failure","risk_alert_attempt","risk_alert_consent_audit","risk_alert_consent","risk_alert_archive","risk_alert_audit","risk_alert_episode","risk_alert_receipt","risk_alert_stream").forEach { c.execSQL("DROP TABLE $it") }
            c.execSQL("PRAGMA user_version=15")
            c.execSQL("UPDATE room_master_table SET identity_hash='11111111111111111111111111111111'")
            c.execSQL("COMMIT")
        }
        key().use { k ->
            val b=backend();b.buildCandidate(ProtectionSource.Plaintext,k)
            assertTrue(b.verifyCopy(ProtectionSource.Plaintext,k))
            assertTrue(b.verifyActive(k,sourceProof()))
            assertTrue(backend().verifyActive(k,sourceProof()))
            assertTrue(b.verifyProtectedSchema(k,sourceProof()))
            k.withBytes { io.github.pasichdev.sealite.SealiteKey.raw(it) }.use { secret ->
                io.github.pasichdev.sealite.SealiteDriver(secret).use { driver ->
                    driver.open(storage.path(ProtectionDatabaseFile.Candidate),1).use { c ->
                        c.prepare("PRAGMA user_version").use { assertTrue(it.step());assertEquals(20L,it.getLong(0)) }
                        c.prepare("SELECT pass_hash FROM user ORDER BY user_id").use {
                            assertTrue(it.step());assertEquals("FIRST_HASH",it.getText(0));assertTrue(it.step());assertEquals("SECOND_HASH",it.getText(0));assertFalse(it.step())
                        }
                    }
                }
            }
        }
        BundledSQLiteDriver().open(storage.path(ProtectionDatabaseFile.Source),1).use { c ->
            c.prepare("PRAGMA user_version").use { assertTrue(it.step());assertEquals(15L,it.getLong(0)) }
        }
    }
    suspend fun preservesTwoAccounts() {
        seedSource()
        key().use { k ->
            val b=backend();assertTrue(b.preflightPlaintext());b.buildCandidate(ProtectionSource.Plaintext,k)
            assertTrue(b.verifyCopy(ProtectionSource.Plaintext,k));assertTrue(b.migrateAndVerify(ProtectionSource.Plaintext,k));assertTrue(b.verifyActive(k,sourceProof()))
        }
        // Original remains readable and both source accounts retain credentials.
        BundledSQLiteDriver().open(storage.path(ProtectionDatabaseFile.Source),1).use { c ->
            c.prepare("SELECT pass_hash FROM user ORDER BY user_id").use { s ->
                assertTrue(s.step());assertEquals("FIRST_HASH",s.getText(0));assertTrue(s.step());assertEquals("SECOND_HASH",s.getText(0));assertFalse(s.step())
            }
        }
    }
    suspend fun freshInstallation() {
        key().use { k ->
            val b=backend();b.buildCandidate(ProtectionSource.Fresh,k)
            repeat(2) { assertTrue(b.verifyCopy(ProtectionSource.Fresh,k)) }
            assertTrue(b.migrateAndVerify(ProtectionSource.Fresh,k));assertTrue(b.verifyActive(k,sourceProof()))
            assertFalse(storage.hasFootprint(ProtectionDatabaseFile.Source));assertFalse(storage.hasFootprint(ProtectionDatabaseFile.RetryReference))
        }
    }
    suspend fun migratedRestartUsesNewReference() {
        seedSource(true)
        key().use { k ->
            val first=backend();first.buildCandidate(ProtectionSource.Plaintext,k);assertTrue(first.migrateAndVerify(ProtectionSource.Plaintext,k))
            val resumed=backend();assertTrue(resumed.migrateAndVerify(ProtectionSource.Plaintext,k));assertTrue(resumed.verifyActive(k,sourceProof()))
            assertTrue(storage.hasFootprint(ProtectionDatabaseFile.RetryReference))
        }
    }
    suspend fun partialReferencePreserved() {
        seedSource()
        key().use { k ->
            val b=backend();b.buildCandidate(ProtectionSource.Plaintext,k);storage.reserveEmpty(ProtectionDatabaseFile.Reference)
            assertTrue(b.migrateAndVerify(ProtectionSource.Plaintext,k));assertEquals(0L,storage.probe.read(ProtectionDatabaseFile.Reference.fileName,0).length)
        }
    }
    suspend fun exhaustedSlotsStop() {
        seedSource()
        key().use { k ->
            val b=backend();b.buildCandidate(ProtectionSource.Plaintext,k)
            storage.reserveEmpty(ProtectionDatabaseFile.Reference);storage.reserveEmpty(ProtectionDatabaseFile.RetryReference)
            assertFailsWith<IllegalStateException> { b.migrateAndVerify(ProtectionSource.Plaintext,k) }
            for(file in listOf(ProtectionDatabaseFile.Reference,ProtectionDatabaseFile.RetryReference)) assertEquals(0L,storage.probe.read(file.fileName,0).length)
        }
    }
    suspend fun wrongKeyDoesNotResetCandidate() {
        seedSource()
        key().use { k ->
            val b=backend();b.buildCandidate(ProtectionSource.Plaintext,k)
            key(9).use { wrong -> assertFails { b.verifyActive(wrong,sourceProof()) } }
            assertTrue(b.verifyActive(k,sourceProof()))
        }
    }
    suspend fun missingCandidateIsNotCreated() {
        key().use { assertFailsWith<IllegalStateException> { backend().verifyActive(it,sourceProof()) } }
        assertFalse(storage.hasFootprint(ProtectionDatabaseFile.Candidate))
    }
    suspend fun noOverwriteOrSourceFallback() {
        seedSource()
        key().use { k ->
            val b=backend();assertFailsWith<IllegalStateException> { b.buildCandidate(ProtectionSource.Fresh,k) }
            b.buildCandidate(ProtectionSource.Plaintext,k)
            assertFailsWith<IllegalStateException> { b.buildCandidate(ProtectionSource.Plaintext,k) }
            assertTrue(b.verifyCopy(ProtectionSource.Plaintext,k))
        }
    }
}

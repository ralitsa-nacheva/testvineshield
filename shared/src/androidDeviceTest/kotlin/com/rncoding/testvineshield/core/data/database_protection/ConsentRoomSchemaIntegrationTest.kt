package com.rncoding.testvineshield.core.data.database_protection

import androidx.room.Room
import androidx.room.useReaderConnection
import androidx.sqlite.*
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.local.database.*
import com.rncoding.testvineshield.core.data.local.database.entities.UserEntity
import com.rncoding.testvineshield.core.data.disease_risk.alerts.*
import io.github.pasichdev.sealite.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.*
import java.io.File
import java.util.UUID

class ConsentRoomSchemaIntegrationTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun builder(path:String)=Room.databaseBuilder<VineshieldDatabase>(context,path)
    private suspend fun checkUpgrade(driver:SQLiteDriver,native:Boolean) {
        val folder=File(context.cacheDir,"consent-room-${UUID.randomUUID()}").apply {check(mkdirs())}
        val path=File(folder,"database.sqlite").absolutePath
        try {
            val canonical=roomSourceSchemaProof { Room.inMemoryDatabaseBuilder<VineshieldDatabase>(context) }.canonicalSnapshot()
            var db=buildVineshieldDatabase(builder(path),driver)
            try {
                db.userDao().insertUser(UserEntity(email="preserve@example.invalid",passwordHash="HASH",passwordSalt="SALT"))
                db.useReaderConnection { it.usePrepared("SELECT count(*) FROM risk_alert_consent") {s ->check(s.step());assertEquals(0L,s.getLong(0))} }
            } finally {db.close()}
            driver.open(path).use {c ->
                assertEquals(canonical,sourceSchemaSnapshot(c))
                // Declared structural16 fixture, never represented as a historical generated identity.
                c.execSQL("BEGIN IMMEDIATE")
                c.execSQL("DROP TRIGGER weather_source_change");c.execSQL(RiskContextCleanupTrigger.legacyCreateStatement)
                RiskAlertConsentRevocationSchema.names.forEach {c.execSQL("DROP TRIGGER $it")}
                c.execSQL("DROP TABLE risk_input_failure");c.execSQL("DROP TABLE risk_alert_attempt");c.execSQL("DROP TABLE risk_alert_consent_audit");c.execSQL("DROP TABLE risk_alert_consent")
                c.execSQL("UPDATE room_master_table SET identity_hash='11111111111111111111111111111111' WHERE id=42")
                c.execSQL("PRAGMA user_version=16");c.execSQL("COMMIT")
                if(native) {
                    c.execSQL("PRAGMA foreign_keys=ON");c.execSQL("PRAGMA synchronous=FULL")
                    assertEquals(ContextCleanupSchemaUpgradeOutcome.Upgraded,SQLiteContextCleanupSchemaUpgrade().upgrade(c,canonical))
                }
            }
            db=buildVineshieldDatabase(builder(path),driver)
            try {db.useReaderConnection {it.usePrepared("SELECT pass_hash,pass_salt FROM user") {s ->check(s.step());assertEquals("HASH",s.getText(0));assertEquals("SALT",s.getText(1));assertFalse(s.step())}}}
            finally {db.close()}
            driver.open(path).use {c ->
                assertEquals(canonical,sourceSchemaSnapshot(c))
                for(table in listOf("risk_alert_consent","risk_alert_consent_audit")) c.prepare("SELECT count(*) FROM $table").use {assertTrue(it.step());assertEquals(0L,it.getLong(0))}
            }
        } finally {check(folder.deleteRecursively())}
    }
    @Test fun ordinaryRoomMigrationMatchesFreshGenerated20()=runBlocking {checkUpgrade(BundledSQLiteDriver(),false)}
    @Test fun protectedNativeUpgradeMatchesFreshGenerated20()=runBlocking {
        SealiteKey.raw(ByteArray(32){7}).use {key ->SealiteDriver(key).use {checkUpgrade(it,true)}}
    }

    private suspend fun checkContext19Upgrade(driver:SQLiteDriver,native:Boolean) {
        val folder=File(context.cacheDir,"context20-room-${UUID.randomUUID()}").apply {check(mkdirs())}
        val path=File(folder,"database.sqlite").absolutePath
        try {
            val canonical=roomSourceSchemaProof {Room.inMemoryDatabaseBuilder<VineshieldDatabase>(context)}.canonicalSnapshot()
            assertEquals(20L,canonical.version)
            var db=buildVineshieldDatabase(builder(path),driver)
            var owner=0L
            try {
                owner=db.userDao().insertUser(UserEntity(email="context20@example.invalid",passwordHash="HASH20",passwordSalt="SALT20"))
                com.rncoding.testvineshield.core.data.backup.seedProtectedRestoreGraph(db,owner)
                val tx=RoomRiskSnapshotTransactions(db)
                tx.write {it.execute("UPDATE risk_alert_receipt SET evaluation_id=100")}
            } finally {db.close()}
            driver.open(path).use {c ->
                assertEquals(canonical,sourceSchemaSnapshot(c))
                // Declared structural19 fixture, not a claim about a historical generated identity.
                c.execSQL("BEGIN IMMEDIATE")
                c.execSQL("DROP TRIGGER weather_source_change");c.execSQL(RiskContextCleanupTrigger.legacyCreateStatement)
                c.execSQL("UPDATE room_master_table SET identity_hash='11111111111111111111111111111111' WHERE id=42")
                c.execSQL("PRAGMA user_version=19");c.execSQL("COMMIT")
                assertTrue(SQLiteSourceSchemaProof {canonical}.verify(c))
                if(native) {
                    c.execSQL("PRAGMA foreign_keys=ON");c.execSQL("PRAGMA synchronous=FULL")
                    assertEquals(ContextCleanupSchemaUpgradeOutcome.Upgraded,SQLiteContextCleanupSchemaUpgrade().upgrade(c,canonical))
                    assertEquals(ContextCleanupSchemaUpgradeOutcome.AlreadyCurrent,SQLiteContextCleanupSchemaUpgrade().upgrade(c,canonical))
                }
            }
            db=buildVineshieldDatabase(builder(path),driver)
            try {
                db.useReaderConnection {c ->
                    c.usePrepared("SELECT pass_hash,pass_salt FROM user") {check(it.step());assertEquals("HASH20",it.getText(0));assertEquals("SALT20",it.getText(1));assertFalse(it.step())}
                    c.usePrepared("SELECT evaluation_id FROM risk_alert_receipt") {check(it.step());assertEquals(100L,it.getLong(0));assertFalse(it.step())}
                }
                val tx=RoomRiskSnapshotTransactions(db)
                val type=com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS
                val evaluation=assertNotNull(db.diseaseRiskDao().getLatestEvaluation(100,100,100,type.name))
                db.diseaseRiskDao().upsertEvaluation(evaluation.copy(evaluationId=888))
                tx.write {it.execute("UPDATE vineyard SET latitude=42,longitude=23,time_zone='UTC' WHERE vineyard_id=100")}
                db.useReaderConnection {c ->
                    c.usePrepared("SELECT evaluation_id FROM risk_alert_receipt") {check(it.step());assertEquals(100L,it.getLong(0));assertFalse(it.step())}
                    c.usePrepared("SELECT evaluation_id FROM disease_risk_evaluation") {check(it.step());assertEquals(100L,it.getLong(0));assertFalse(it.step())}
                    c.usePrepared("SELECT count(*) FROM disease_risk_model_state") {check(it.step());assertEquals(0L,it.getLong(0))}
                    c.usePrepared("SELECT user_id FROM vineyard WHERE vineyard_id=100") {check(it.step());assertEquals(owner,it.getLong(0))}
                }
            } finally {db.close()}
            driver.open(path).use {assertEquals(canonical,sourceSchemaSnapshot(it))}
        } finally {check(folder.deleteRecursively())}
    }
    @Test fun ordinary19To20MatchesFreshGenerated20()=runBlocking {checkContext19Upgrade(BundledSQLiteDriver(),false)}
    @Test fun protected19To20MatchesFreshGenerated20()=runBlocking {checkContext19Upgrade(BundledSQLiteDriver(),true)}
    @Test fun keyedOrdinary19To20MatchesFreshGenerated20()=runBlocking {
        SealiteKey.raw(ByteArray(32){7}).use {key ->SealiteDriver(key).use {checkContext19Upgrade(it,false)}}
    }
    @Test fun keyedProtected19To20MatchesFreshGenerated20()=runBlocking {
        SealiteKey.raw(ByteArray(32){7}).use {key ->SealiteDriver(key).use {checkContext19Upgrade(it,true)}}
    }

}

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
                RiskAlertConsentRevocationSchema.names.forEach {c.execSQL("DROP TRIGGER $it")}
                c.execSQL("DROP TABLE risk_input_failure");c.execSQL("DROP TABLE risk_alert_attempt");c.execSQL("DROP TABLE risk_alert_consent_audit");c.execSQL("DROP TABLE risk_alert_consent")
                c.execSQL("UPDATE room_master_table SET identity_hash='11111111111111111111111111111111' WHERE id=42")
                c.execSQL("PRAGMA user_version=16");c.execSQL("COMMIT")
                if(native) {
                    c.execSQL("PRAGMA foreign_keys=ON");c.execSQL("PRAGMA synchronous=FULL")
                    assertEquals(InputFailureSchemaUpgradeOutcome.Upgraded,SQLiteInputFailureSchemaUpgrade().upgrade(c,canonical))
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
    @Test fun ordinaryRoomMigrationMatchesFreshGenerated19()=runBlocking {checkUpgrade(BundledSQLiteDriver(),false)}
    @Test fun protectedNativeUpgradeMatchesFreshGenerated19()=runBlocking {
        SealiteKey.raw(ByteArray(32){7}).use {key ->SealiteDriver(key).use {checkUpgrade(it,true)}}
    }
}

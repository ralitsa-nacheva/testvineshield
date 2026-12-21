package com.rncoding.testvineshield.core.data.database_protection

import androidx.sqlite.*
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class SQLiteSourceSchemaProofTest {
    private fun seed(c:SQLiteConnection,legacy:Boolean=false) {
        c.execSQL("CREATE TABLE user(user_id INTEGER PRIMARY KEY,user_email TEXT NOT NULL,pass_hash TEXT NOT NULL)")
        c.execSQL("CREATE UNIQUE INDEX index_user_email ON user(user_email)")
        c.execSQL("CREATE TABLE occurrence_symptom_cross_ref(occurrence_id INTEGER NOT NULL,symptom_id INTEGER NOT NULL,observed_at TEXT NOT NULL,PRIMARY KEY(occurrence_id,symptom_id${if(legacy) "" else ",observed_at"}))")
        c.execSQL("CREATE TABLE room_master_table(id INTEGER PRIMARY KEY,identity_hash TEXT)")
        c.execSQL("INSERT INTO room_master_table VALUES(42,'0123456789abcdef0123456789abcdef')")
        if(!legacy) {
            com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskInputFailureSchema.statements.forEach(c::execSQL)
        com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertAttemptSchema.statements.forEach(c::execSQL)
            com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertConsentSchema.statements.forEach(c::execSQL)
            c.execSQL("CREATE TABLE vineyard(vineyard_id INTEGER PRIMARY KEY)")
            c.execSQL("CREATE TABLE block(block_id INTEGER PRIMARY KEY)")
            c.execSQL("CREATE TABLE disease(disease_id INTEGER PRIMARY KEY)")
            c.execSQL("CREATE TABLE disease_risk_evaluation(evaluation_id INTEGER PRIMARY KEY)")
            (com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertJournalSchema.statements+
                com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertHistoryArchiveSchema.statements).forEach(c::execSQL)
        } else {
            c.execSQL("CREATE TABLE vineyard(vineyard_id INTEGER PRIMARY KEY)")
            c.execSQL("CREATE TABLE block(block_id INTEGER PRIMARY KEY)")
            c.execSQL("CREATE TABLE disease(disease_id INTEGER PRIMARY KEY)")
            c.execSQL("CREATE TABLE disease_risk_evaluation(evaluation_id INTEGER PRIMARY KEY)")
        }
        c.execSQL(if(legacy) com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskContextCleanupTrigger.legacyCreateStatement else com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskContextCleanupTrigger.createStatement)
        c.execSQL("PRAGMA user_version=${if(legacy) 14 else 20}")
    }
    private fun fixture(block:suspend(SQLiteConnection,SQLiteConnection)->Unit): Unit=runBlocking {
        BundledSQLiteDriver().open(":memory:").use { expected -> BundledSQLiteDriver().open(":memory:").use { source ->
            seed(expected);block(expected,source)
        } }
    }
    private fun proof(expected:SQLiteConnection)=SQLiteSourceSchemaProof { sourceSchemaSnapshot(expected) }
    @Test fun reviewedSixteenProjectionMatches():Unit=fixture {expected,source ->
        seed(source)
        source.execSQL("DROP TABLE risk_input_failure");source.execSQL("DROP TABLE risk_alert_attempt");source.execSQL("DROP TABLE risk_alert_consent_audit");source.execSQL("DROP TABLE risk_alert_consent")
        source.execSQL("DROP TRIGGER weather_source_change");source.execSQL(com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskContextCleanupTrigger.legacyCreateStatement)
        source.execSQL("PRAGMA user_version=16")
        source.execSQL("UPDATE room_master_table SET identity_hash='11111111111111111111111111111111' WHERE id=42")
        assertTrue(proof(expected).verify(source))
    }
    @Test fun currentSchemaMatchesDespiteAccountRows(): Unit=fixture { expected,source ->
        seed(source);source.execSQL("INSERT INTO user VALUES(1,'private','secret')")
        assertTrue(proof(expected).verify(source))
    }
    @Test fun reviewedFourteenPrimaryKeyDeltaMatches(): Unit=fixture { expected,source ->
        seed(source,true);assertTrue(proof(expected).verify(source))
    }
    @Test fun unexpectedTableIsNotHiddenBySqliteLikePattern(): Unit=fixture { expected,source ->
        seed(source);source.execSQL("CREATE TABLE sqliteXunexpected(value TEXT)")
        assertFalse(proof(expected).verify(source))
    }
    @Test fun changedColumnIsRejected(): Unit=fixture { expected,source ->
        seed(source);source.execSQL("ALTER TABLE user ADD COLUMN unreviewed TEXT")
        assertFalse(proof(expected).verify(source))
    }
    @Test fun missingIndexIsRejected(): Unit=fixture { expected,source ->
        seed(source);source.execSQL("DROP INDEX index_user_email")
        assertFalse(proof(expected).verify(source))
    }
    @Test fun unexpectedTriggerIsRejected(): Unit=fixture { expected,source ->
        seed(source);source.execSQL("CREATE TRIGGER unexpected AFTER INSERT ON user BEGIN SELECT 1; END")
        assertFalse(proof(expected).verify(source))
    }
    @Test fun unexpectedIdentityIsRejected(): Unit=fixture { expected,source ->
        seed(source);source.execSQL("UPDATE room_master_table SET identity_hash='different'")
        assertFalse(proof(expected).verify(source))
    }
    @Test fun oldUnsupportedVersionDoesNotConstructCanonicalSchema(): Unit=fixture { _,source ->
        seed(source);source.execSQL("PRAGMA user_version=13")
        assertFalse(SQLiteSourceSchemaProof { error("Must not be called") }.verify(source))
    }
    @Test fun metadataValidationDoesNotReadAccountRows(): Unit=fixture { expected,source ->
        seed(source)
        val guarded=object : SQLiteConnection by source {
            override fun prepare(sql:String): SQLiteStatement {
                check(!sql.contains("FROM user",ignoreCase=true) && !sql.contains("FROM \"user\"",ignoreCase=true))
                return source.prepare(sql)
            }
        }
        assertTrue(proof(expected).verify(guarded))
    }
    @Test fun falseResultReleasesReadTransaction(): Unit=fixture { expected,source ->
        seed(source);source.execSQL("DROP INDEX index_user_email");assertFalse(proof(expected).verify(source))
        source.execSQL("BEGIN IMMEDIATE");source.execSQL("ROLLBACK")
    }
}

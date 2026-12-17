package com.rncoding.testvineshield.core.data.local.database.migrations

import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.local.database.*
import com.rncoding.testvineshield.core.domain.datamodels.ReferenceSymptom
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class WorkspaceCatalogueMigrationTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun <T> raw(name: String, block: (SQLiteConnection) -> T): T {
        val connection = BundledSQLiteDriver().open(context.getDatabasePath(name).absolutePath)
        return try { block(connection) } finally { connection.close() }
    }
    private fun seed(name: String) {
        context.getDatabasePath(name).parentFile?.mkdirs()
        raw(name) { connection ->
            SchemaV2Fixture.create(connection)
            listOf(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7,
                MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12)
                .forEach { it.migrate(connection) }
            connection.execSQL("INSERT INTO user(user_id,user_email,pass_hash,pass_salt) VALUES(500,'second@example.invalid','hash','salt')")
            connection.execSQL("INSERT INTO disease(disease_id,code,name,description,vectors,factors,treatment_suggestion,is_predefined) VALUES(700,'legacy-custom','Unknown creator','','','','',0)")
            val reference = ReferenceSymptom.LEAF_OIL_SPOT
            connection.prepare("INSERT INTO symptom(symptom_id,code,name,plant_part,phenological_stage,notes) VALUES(701,?,?,?,?, '')").use {
                it.bindText(1,reference.code); it.bindText(2,reference.label)
                it.bindText(3,reference.plantPart); it.bindText(4,reference.referenceStage.dbValue); it.step()
            }
            connection.prepare("INSERT INTO symptom(symptom_id,code,name,plant_part,phenological_stage,notes) VALUES(702,?,'Custom code collision','Leaf','leaf_development','')").use {
                it.bindText(1,reference.code); it.step()
            }
            connection.execSQL("PRAGMA user_version=12")
        }
    }
    private fun columns(connection: SQLiteConnection): Map<String,List<String>> {
        val names = connection.prepare("SELECT name FROM sqlite_master WHERE type='table' AND name NOT GLOB 'sqlite_*' AND name!='room_master_table'").use { statement ->
            buildList { while(statement.step()) add(statement.getText(0)) }
        }
        return names.associateWith { name -> connection.prepare("PRAGMA table_info(`$name`)").use { statement ->
            buildList { while(statement.step()) add(statement.getText(1)) }
        } }
    }
    private fun rows(connection: SQLiteConnection, fields: Map<String,List<String>>) = fields.mapValues { (table, names) ->
        connection.prepare("SELECT " + names.joinToString { "quote(`$it`)" } + " FROM `$table`").use { statement ->
            buildList { while(statement.step()) add(names.indices.map { statement.getText(it) }) }.sortedBy { it.toString() }
        }
    }
    @Test fun v12UpgradePreservesAllOldColumnsAndSeparatesExistingOwners(): Unit = runBlocking {
        val name = "p02a-preserve-${UUID.randomUUID()}.db"
        seed(name)
        val fields = raw(name) { columns(it) }
        val before = raw(name) { rows(it, fields) }
        var database: VineshieldDatabase? = null
        try {
            database = buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context, name))
            val a = assertNotNull(database.workspaceCatalogueDao().workspaceForOwner(1))
            val b = assertNotNull(database.workspaceCatalogueDao().workspaceForOwner(500))
            assertNotEquals(a,b)
            assertNull(assertNotNull(database.diseaseDao().getDiseaseById(700)).workspaceId)
            assertTrue(database.symptomDao().getSymptomById(701).isPredefined)
            assertFalse(database.symptomDao().getSymptomById(702).isPredefined)
            assertEquals(701L,database.diseaseOccurrenceDao().findReferenceSymptomId(ReferenceSymptom.LEAF_OIL_SPOT.code))
            database.close(); database = null
            raw(name) { connection ->
                assertEquals(before, rows(connection,fields))
                connection.prepare("PRAGMA foreign_key_check").use { assertFalse(it.step()) }
            }
        } finally { database?.close(); context.deleteDatabase(name) }
    }
    @Test fun injectedMigrationFailureRollsBackAndNormalRetryWorks(): Unit = runBlocking {
        val name = "p02a-rollback-${UUID.randomUUID()}.db"
        seed(name)
        val fields = raw(name) { columns(it) }
        val before = raw(name) { rows(it, fields) }
        val broken = object : Migration(12,13) {
            override fun migrate(connection: SQLiteConnection) {
                MIGRATION_12_13.migrate(connection)
                error("Injected workspace migration failure")
            }
        }
        val failing = Room.databaseBuilder<VineshieldDatabase>(context,name)
            .addMigrations(broken, MIGRATION_13_14, MIGRATION_14_15).setDriver(BundledSQLiteDriver()).build()
        try {
            assertFailsWith<Exception> { failing.workspaceCatalogueDao().workspaceForOwner(1) }
            failing.close()
            raw(name) { connection ->
                assertEquals(before,rows(connection,fields))
                connection.prepare("PRAGMA user_version").use { assertTrue(it.step()); assertEquals(12L,it.getLong(0)) }
            }
            val retry = buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,name))
            try { assertNotNull(retry.workspaceCatalogueDao().workspaceForOwner(1)) } finally { retry.close() }
        } finally { failing.close(); context.deleteDatabase(name) }
    }

    @Test fun v13UpgradePreservesAllColumnsAndExistingScopes(): Unit = runBlocking {
        val name = "p02b-v13-${UUID.randomUUID()}.db"
        seed(name)
        raw(name) { connection -> MIGRATION_12_13.migrate(connection); connection.execSQL("PRAGMA user_version=13") }
        val fields = raw(name) { columns(it) }
        val before = raw(name) { rows(it,fields) }
        val database = buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,name))
        try {
            assertNotNull(database.workspaceCatalogueDao().workspaceForOwner(1))
            database.close()
            raw(name) { connection ->
                assertEquals(before,rows(connection,fields))
                connection.prepare("PRAGMA user_version").use { assertTrue(it.step()); assertEquals(17L,it.getLong(0)) }
            }
        } finally { database.close(); context.deleteDatabase(name) }
    }

    @Test fun v14UpgradePreservesOriginalSightingAndAllowsRepeatAfterReopen(): Unit = runBlocking {
        val name = "p03-repeat-${UUID.randomUUID()}.db"
        seed(name)
        raw(name) { connection ->
            MIGRATION_12_13.migrate(connection); MIGRATION_13_14.migrate(connection)
            connection.execSQL("INSERT INTO disease_occurrence(occurrence_id,disease_id,vineyard_id,block_id,observed_at,severity,status,created_at,updated_at) VALUES(800,700,10,20,'2026-01-01',20,'active',100,100)")
            connection.execSQL("INSERT INTO occurrence_symptom_cross_ref VALUES(800,701,'2026-01-02','legacy severity','old note')")
            connection.execSQL("PRAGMA user_version=14")
        }
        val fields = raw(name) { columns(it) }
        val before = raw(name) { rows(it,fields) }
        val database = buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,name))
        try {
            assertNotNull(database.workspaceCatalogueDao().workspaceForOwner(1))
            database.close()
            raw(name) { connection ->
                assertEquals(before,rows(connection,fields))
                connection.execSQL("INSERT INTO occurrence_symptom_cross_ref VALUES(800,701,'2026-01-03','','second note')")
                connection.prepare("PRAGMA foreign_key_check").use { assertFalse(it.step()) }
            }
            val reopened = buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,name))
            try {
                assertEquals(2,reopened.diseaseOccurrenceDao().getRiskSymptomsForOccurrence(800).size)
            } finally { reopened.close() }
        } finally { database.close(); context.deleteDatabase(name) }
    }

    @Test fun v14RepeatMigrationFailureRestoresOriginalPrimaryKeyAndRows(): Unit = runBlocking {
        val name = "p03-rollback-${UUID.randomUUID()}.db"
        seed(name)
        raw(name) { connection ->
            MIGRATION_12_13.migrate(connection); MIGRATION_13_14.migrate(connection)
            connection.execSQL("INSERT INTO disease_occurrence(occurrence_id,disease_id,vineyard_id,block_id,observed_at,severity,status,created_at,updated_at) VALUES(800,700,10,20,'2026-01-01',20,'active',100,100)")
            connection.execSQL("INSERT INTO occurrence_symptom_cross_ref VALUES(800,701,'2026-01-02','','original')")
            connection.execSQL("PRAGMA user_version=14")
        }
        val fields = raw(name) { columns(it) }
        val before = raw(name) { rows(it,fields) }
        val broken = object : Migration(14,15) {
            override fun migrate(connection: SQLiteConnection) { MIGRATION_14_15.migrate(connection); error("Injected repeat migration failure") }
        }
        val failing = Room.databaseBuilder<VineshieldDatabase>(context,name).addMigrations(broken, com.rncoding.testvineshield.core.data.local.database.migrations.MIGRATION_15_16).setDriver(BundledSQLiteDriver()).build()
        try {
            assertFailsWith<Exception> { failing.workspaceCatalogueDao().workspaceForOwner(1) }
            failing.close()
            raw(name) { connection ->
                assertEquals(before,rows(connection,fields))
                connection.prepare("PRAGMA user_version").use { assertTrue(it.step()); assertEquals(14L,it.getLong(0)) }
                connection.prepare("PRAGMA table_info(occurrence_symptom_cross_ref)").use { statement ->
                    var keys = 0
                    while (statement.step()) if (statement.getLong(5) > 0) keys++
                    assertEquals(2,keys)
                }
            }
            val retry = buildVineshieldDatabase(Room.databaseBuilder<VineshieldDatabase>(context,name))
            try { assertNotNull(retry.workspaceCatalogueDao().workspaceForOwner(1)) } finally { retry.close() }
        } finally { failing.close(); context.deleteDatabase(name) }
    }
}

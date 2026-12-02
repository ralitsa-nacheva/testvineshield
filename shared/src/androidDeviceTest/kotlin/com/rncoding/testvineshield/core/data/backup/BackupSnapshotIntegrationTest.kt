package com.rncoding.testvineshield.core.data.backup

import androidx.room.Room
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import com.rncoding.testvineshield.core.data.local.database.buildVineshieldDatabase
import com.rncoding.testvineshield.core.data.local.database.entities.*
import com.rncoding.testvineshield.core.domain.backup.*
import com.rncoding.testvineshield.core.domain.error.*
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class BackupSnapshotIntegrationTest {
    private lateinit var db: VineshieldDatabase
    private var owner = 0L
    private var vineyard = 0L
    private val date = LocalDate(2026, 12, 1)
    @Before fun prepare(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = buildVineshieldDatabase(Room.inMemoryDatabaseBuilder<VineshieldDatabase>(context))
        owner = db.userDao().insertUser(UserEntity(email = "snapshot-owner@example.invalid", passwordHash = "NEVER_EXPORT", passwordSalt = "NEVER_EXPORT_SALT"))
        val other = db.userDao().insertUser(UserEntity(email = "snapshot-other@example.invalid", passwordHash = "OTHER_SECRET", passwordSalt = "OTHER_SALT"))
        vineyard = addVineyard(owner, "Лозе 🌿")
        addVineyard(other, "PRIVATE_OTHER_OWNER")
        db.diseaseDao().insertPredefinedDiseases(listOf(DiseaseEntity(0, "snapshot-fixture", "Shared reference", "", "", "", "", true)))
    }
    @After fun cleanup() { db.close() }
    private suspend fun addVineyard(userId: Long, name: String) = db.vineyardDao().insertVineyard(VineyardEntity(
        userId = userId, name = name, size = 1.25, country = "BG", city = "", latitude = 42.7,
        longitude = 23.3, timeZone = "Europe/Sofia", elevation = null, sortOrder = 0, createdAt = date, updatedAt = date))
    private fun failure(result: Result<OwnedBackupSnapshot, AppError>) =
        assertIs<BackupSnapshotException>(assertIs<DatabaseError.Unknown>(assertIs<Result.Error<*>>(result).error).cause).reason

    @Test fun allQueriesRunOnRealSchemaAndPreserveOwnedValues(): Unit = runBlocking {
        val result = assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(db).capture(owner, 100)).data
        assertEquals(26, result.tables.size)
        assertFalse(result.tables.any { it.name in setOf("user", "security_settings") })
        val table = result.tables.single { it.name == "vineyard" }
        assertEquals(1, table.rows.size)
        val row = table.columns.zip(table.rows.single()).toMap()
        assertEquals(BackupValue.Integer(vineyard), row["vineyard_id"])
        assertEquals(BackupValue.Text("Лозе 🌿"), row["name"])
        assertEquals(BackupValue.Real(1.25), row["size"])
        assertEquals(BackupValue.Null, row["elevation"])
        assertEquals(BackupValue.Null, row["size_unit"])
        // Database user records still exist; snapshot did not delete or reset credentials.
        assertEquals("snapshot-owner@example.invalid", db.userDao().getUserById(owner)?.email)
        assertEquals(1, result.tables.single { it.name == "disease" }.rows.size)
    }
    @Test fun rowBudgetFailsInsteadOfReturningTruncatedData(): Unit = runBlocking {
        assertEquals(BackupSnapshotFailure.Limit,
            failure(BackupSnapshotRepositoryImpl(db, BackupSnapshotLimits(rows = 1)).capture(owner, 100)))
    }
    @Test fun missingOwnerIsNotAnEmptySuccessfulBackup(): Unit = runBlocking {
        assertEquals(BackupSnapshotFailure.MissingOwner, failure(BackupSnapshotRepositoryImpl(db).capture(Long.MAX_VALUE, 100)))
    }
    @Test fun crossVineyardActivityIsRejectedWithoutChangingSource(): Unit = runBlocking {
        val secondVineyard = addVineyard(owner, "Second owned")
        val block = db.blockDao().insertBlock(BlockEntity(0, secondVineyard, "Second block", null, "", "", "", null, null, null, null))
        db.useWriterConnection { connection ->
            connection.usePrepared("""INSERT INTO activity(activity_id,vineyard_id,block_id,activity_type,activity_description,season,priority,status,planned_at,created_at,updated_at)
                VALUES(900,?1,?2,'pruning','fixture','2026','medium','planned','2026-12-01',0,0)""") {
                it.bindLong(1, vineyard); it.bindLong(2, block); it.step()
            }
        }
        assertEquals(BackupSnapshotFailure.InvalidGraph, failure(BackupSnapshotRepositoryImpl(db).capture(owner, 100)))
    }
    @Test fun unexpectedColumnFailsClosed(): Unit = runBlocking {
        db.useWriterConnection { connection ->
            connection.usePrepared("ALTER TABLE vineyard ADD COLUMN unreviewed_column TEXT") { it.step() }
        }
        assertEquals(BackupSnapshotFailure.Schema, failure(BackupSnapshotRepositoryImpl(db).capture(owner, 100)))
    }
}

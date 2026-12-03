package com.rncoding.testvineshield.core.data.local.database.daos

import androidx.room.Room
import androidx.room.useWriterConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.local.database.*
import com.rncoding.testvineshield.core.data.local.database.entities.*
import com.rncoding.testvineshield.core.data.local.database.seed.DiseaseCatalogueSeeder
import com.rncoding.testvineshield.core.data.local.mappers.*
import com.rncoding.testvineshield.core.data.repository.WorkspaceCatalogueRepositoryImpl
import com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserSource
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.PhenologicalStage
import com.rncoding.testvineshield.core.data.backup.BackupSnapshotRepositoryImpl
import com.rncoding.testvineshield.core.domain.error.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class WorkspaceCatalogueIntegrationTest {
    private lateinit var db: VineshieldDatabase
    private val user = MutableStateFlow<UserDomainModel?>(null)
    private lateinit var repository: WorkspaceCatalogueRepositoryImpl
    private lateinit var first: UserDomainModel
    private lateinit var second: UserDomainModel
    @Before fun prepare(): Unit = runBlocking {
        db = buildVineshieldDatabase(Room.inMemoryDatabaseBuilder<VineshieldDatabase>(
            InstrumentationRegistry.getInstrumentation().targetContext))
        fun entity(email: String) = UserEntity(email = email, passwordHash = "secret", passwordSalt = "salt")
        first = UserDomainModel(db.userDao().insertUser(entity("first@example.invalid")), "first@example.invalid")
        second = UserDomainModel(db.userDao().insertUser(entity("second@example.invalid")), "second@example.invalid")
        repository = WorkspaceCatalogueRepositoryImpl(db, object : AuthenticatedUserSource {
            override fun currentUserOrNull() = user.value
            override fun observeUser(): Flow<UserDomainModel?> = user
        }, DiseaseMapper(), SymptomMapper())
        DiseaseCatalogueSeeder(db).seed()
        user.value = first
    }
    @After fun close() { db.close() }
    private fun disease() = DiseaseDomainModel(0, "local-code", "Private disease", "", "", "", "")
    private fun symptom() = SymptomDomainModel(0, null, "Private symptom", "Leaf", PhenologicalStage.LEAF_DEVELOPMENT, "")

    @Test fun existingAndNewAccountsHaveDifferentWorkspaces(): Unit = runBlocking {
        val a = assertNotNull(db.workspaceCatalogueDao().workspaceForOwner(first.userId))
        val b = assertNotNull(db.workspaceCatalogueDao().workspaceForOwner(second.userId))
        assertNotEquals(a, b)
    }
    @Test fun customDiseaseIsPrivateAndCodeMayRepeatInAnotherWorkspace(): Unit = runBlocking {
        val id = repository.createDisease(disease())
        user.value = second
        assertNull(repository.getDisease(id))
        assertFalse(repository.updateDisease(disease().copy(diseaseId = id, name = "Intrusion")))
        assertFalse(repository.deleteDisease(id))
        assertEquals(3, repository.observeDiseases().first().size)
        val own = repository.createDisease(disease())
        assertNotEquals(id, own)
        user.value = first
        assertNotNull(repository.getDisease(id))
        assertNull(repository.getDisease(own))
    }
    @Test fun customSymptomCannotBeReadChangedOrDeletedAcrossAccounts(): Unit = runBlocking {
        val id = repository.createSymptom(symptom())
        user.value = second
        assertTrue(repository.observeSymptoms().first().isEmpty())
        assertFalse(repository.updateSymptom(symptom().copy(symptomId = id, name = "Intrusion")))
        assertFalse(repository.deleteSymptom(id))
        user.value = first
        assertTrue(repository.updateSymptom(symptom().copy(symptomId = id, name = "Revised")))
        assertEquals("Revised", repository.observeSymptoms().first().single().name)
        assertTrue(repository.deleteSymptom(id))
    }
    @Test fun protectedEntriesAreSharedAndCannotBeChanged(): Unit = runBlocking {
        val builtIn = repository.observeDiseases().first().first()
        assertFalse(repository.deleteDisease(builtIn.diseaseId))
        user.value = second
        assertEquals(builtIn, repository.getDisease(builtIn.diseaseId))
        assertFailsWith<Exception> {
            db.useWriterConnection { connection ->
                connection.usePrepared("UPDATE disease SET name = 'changed' WHERE disease_id = ?1") {
                    it.bindLong(1, builtIn.diseaseId); it.step()
                }
            }
        }
        assertEquals(builtIn, repository.getDisease(builtIn.diseaseId))
    }
    @Test fun legacyRowsAreRetainedButNotClaimedOrExported(): Unit = runBlocking {
        val id = db.diseaseDao().insertDisease(DiseaseEntity(0, null, "Unknown creator", "", "", "", ""))
        assertNotNull(db.diseaseDao().getDiseaseById(id))
        assertNull(repository.getDisease(id))
        val result = assertIs<Result.Error<*>>(BackupSnapshotRepositoryImpl(db).capture(first.userId, 100))
        assertEquals(BackupError(BackupFailure.CatalogueOwnership), result.error)
        assertNotNull(db.diseaseDao().getDiseaseById(id))
    }
    @Test fun logoutClearsCatalogueAndRejectsWrites(): Unit = runBlocking {
        user.value = null
        assertTrue(repository.observeDiseases().first().isEmpty())
        assertFailsWith<IllegalStateException> { repository.createDisease(disease()) }
    }
    @Test fun newBackupContainsOnlyOwnedCustomCatalogueAndNoCredentials(): Unit = runBlocking {
        val own = repository.createDisease(disease())
        user.value = second
        repository.createDisease(disease().copy(name = "PRIVATE_OTHER"))
        val snapshot = assertIs<Result.Success<com.rncoding.testvineshield.core.domain.backup.OwnedBackupSnapshot>>(
            BackupSnapshotRepositoryImpl(db).capture(first.userId, 100)).data
        assertEquals(3, snapshot.payloadVersion)
        assertEquals(15, snapshot.sourceRoomVersion)
        assertFalse(snapshot.toString().contains("PRIVATE_OTHER"))
        val rows = snapshot.tables.single { it.name == "disease" }
        assertEquals(4, rows.rows.size)
        assertTrue(rows.rows.any { it[rows.columns.indexOf("disease_id")] == com.rncoding.testvineshield.core.domain.backup.BackupValue.Integer(own) })
        assertFalse(snapshot.tables.any { it.name == "user" || it.name == "security_settings" })
    }
}

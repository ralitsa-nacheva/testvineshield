package com.rncoding.testvineshield.core.data.local.database.daos

import androidx.room.Room
import androidx.room.useWriterConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.local.database.*
import com.rncoding.testvineshield.core.data.local.database.entities.*
import com.rncoding.testvineshield.core.data.local.mappers.*
import com.rncoding.testvineshield.core.data.repository.WorkspaceCatalogueRepositoryImpl
import com.rncoding.testvineshield.core.data.backup.BackupSnapshotRepositoryImpl
import com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserSource
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.PhenologicalStage
import com.rncoding.testvineshield.core.domain.backup.OwnedBackupSnapshot
import com.rncoding.testvineshield.core.domain.error.CatalogueError
import com.rncoding.testvineshield.core.domain.error.CatalogueFailure
import com.rncoding.testvineshield.core.domain.error.Result
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class LegacyCatalogueAssignmentIntegrationTest {
    private lateinit var db: VineshieldDatabase
    private lateinit var repo: WorkspaceCatalogueRepositoryImpl
    private lateinit var user: UserDomainModel
    private var disease = 0L
    private var symptom = 0L
    @Before fun prepare(): Unit = runBlocking {
        db = buildVineshieldDatabase(Room.inMemoryDatabaseBuilder<VineshieldDatabase>(InstrumentationRegistry.getInstrumentation().targetContext))
        user = UserDomainModel(db.userDao().insertUser(UserEntity(email="only@example.invalid",passwordHash="hash",passwordSalt="salt")),"only@example.invalid")
        repo = WorkspaceCatalogueRepositoryImpl(db,object : AuthenticatedUserSource {
            override fun currentUserOrNull() = user
            override fun observeUser(): Flow<UserDomainModel?> = flowOf(user)
        },DiseaseMapper(),SymptomMapper())
        disease = db.diseaseDao().insertDisease(DiseaseEntity(0,null,"Legacy private","original","","",""))
        db.symptomDao().upsertSymptom(SymptomEntity(700,null,"Legacy sign","Leaf",PhenologicalStage.LEAF_DEVELOPMENT,"old note"))
        symptom = 700
        db.useWriterConnection { connection ->
            connection.usePrepared("INSERT INTO disease_symptom_cross_ref(disease_id,symptom_id) VALUES(?1,?2)") {
                it.bindLong(1,disease);it.bindLong(2,symptom);it.step()
            }
        }
    }
    @After fun close() { db.close() }
    private fun failure(result: Result<Unit,CatalogueError>) = assertIs<Result.Error<CatalogueError>>(result).error.reason
    @Test fun explicitAssignmentPreservesIdsContentLinksAndUnblocksBackup(): Unit = runBlocking {
        val data = repo.observeCatalogue().first()
        assertTrue(data.legacy.canAssign); assertTrue(data.diseases.isEmpty()); assertTrue(data.symptoms.isEmpty())
        assertIs<Result.Error<*>>(BackupSnapshotRepositoryImpl(db).capture(user.userId,100))
        assertIs<Result.Success<Unit>>(repo.applyChange(user.userId,CatalogueChange.AssignLegacy(assertIs<Result.Success<LegacyCataloguePreview>>(repo.previewLegacy(user.userId)).data)))
        val assigned = repo.observeCatalogue().first()
        assertFalse(assigned.legacy.hasEntries)
        assertEquals(disease,assigned.diseases.single().diseaseId)
        assertEquals("original",assigned.diseases.single().description)
        assertEquals(symptom,assigned.symptoms.single().symptomId)
        assertEquals(listOf(CatalogueLink(disease,symptom)),assigned.links)
        assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(db).capture(user.userId,100))
    }
    @Test fun accountAddedAfterPreviewPreventsEveryAssignment(): Unit = runBlocking {
        val preview = assertIs<Result.Success<LegacyCataloguePreview>>(repo.previewLegacy(user.userId)).data
        db.userDao().insertUser(UserEntity(email="other@example.invalid",passwordHash="hash",passwordSalt="salt"))
        assertEquals(CatalogueFailure.NotAllowed,failure(repo.applyChange(user.userId,CatalogueChange.AssignLegacy(preview))))
        assertNull(db.diseaseDao().getDiseaseById(disease)?.workspaceId)
        assertNull(db.symptomDao().getSymptomById(symptom).workspaceId)
    }
    @Test fun removedSecondAccountDoesNotMakeItsOrphanWorkspaceClaimable(): Unit = runBlocking {
        val other = db.userDao().insertUser(UserEntity(email="other@example.invalid",passwordHash="hash",passwordSalt="salt"))
        db.userDao().deleteUser(other)
        assertFalse(repo.observeCatalogue().first().legacy.canAssign)
        assertEquals(CatalogueFailure.NotAllowed,assertIs<Result.Error<CatalogueError>>(repo.previewLegacy(user.userId)).error.reason)
    }
    @Test fun symptomWriteFailureRollsBackEarlierDiseaseAssignment(): Unit = runBlocking {
        val preview = assertIs<Result.Success<LegacyCataloguePreview>>(repo.previewLegacy(user.userId)).data
        db.useWriterConnection { connection ->
            connection.usePrepared("CREATE TRIGGER fail_legacy_symptom BEFORE UPDATE ON symptom BEGIN SELECT RAISE(ABORT,'Injected failure'); END") { it.step() }
        }
        assertEquals(CatalogueFailure.Unavailable,failure(repo.applyChange(user.userId,CatalogueChange.AssignLegacy(preview))))
        assertNull(db.diseaseDao().getDiseaseById(disease)?.workspaceId)
        assertNull(db.symptomDao().getSymptomById(symptom).workspaceId)
        assertEquals(preview.summary,repo.observeCatalogue().first().legacy)
    }

    @Test fun changingLegacyContentsAfterPreviewRejectsAssignment(): Unit = runBlocking {
        val preview = assertIs<Result.Success<LegacyCataloguePreview>>(repo.previewLegacy(user.userId)).data
        assertEquals(1,db.diseaseDao().updateCustomDisease(disease,null,"Changed","original","","",""))
        assertEquals(CatalogueFailure.Conflict,failure(repo.applyChange(user.userId,CatalogueChange.AssignLegacy(preview))))
        assertNull(db.diseaseDao().getDiseaseById(disease)?.workspaceId)
        assertNull(db.symptomDao().getSymptomById(symptom).workspaceId)
    }
}

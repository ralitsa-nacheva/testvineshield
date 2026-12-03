package com.rncoding.testvineshield.core.data.local.database.daos

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.local.database.*
import com.rncoding.testvineshield.core.data.local.database.entities.UserEntity
import com.rncoding.testvineshield.core.data.local.database.seed.DiseaseCatalogueSeeder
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
import com.rncoding.testvineshield.core.domain.usecases.disease.ManageWorkspaceCatalogueUseCase
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class CatalogueEditorIntegrationTest {
    private lateinit var db: VineshieldDatabase
    private lateinit var repo: WorkspaceCatalogueRepositoryImpl
    private lateinit var manage: ManageWorkspaceCatalogueUseCase
    private val user = MutableStateFlow<UserDomainModel?>(null)
    private lateinit var first: UserDomainModel
    private lateinit var second: UserDomainModel
    @Before fun prepare(): Unit = runBlocking {
        db = buildVineshieldDatabase(Room.inMemoryDatabaseBuilder<VineshieldDatabase>(InstrumentationRegistry.getInstrumentation().targetContext))
        suspend fun account(email: String) = UserDomainModel(db.userDao().insertUser(UserEntity(email = email,passwordHash = "hash",passwordSalt = "salt")),email)
        first = account("one@example.invalid"); second = account("two@example.invalid"); user.value = first
        repo = WorkspaceCatalogueRepositoryImpl(db,object : AuthenticatedUserSource {
            override fun currentUserOrNull() = user.value
            override fun observeUser(): Flow<UserDomainModel?> = user
        },DiseaseMapper(),SymptomMapper())
        manage = ManageWorkspaceCatalogueUseCase(repo)
        DiseaseCatalogueSeeder(db).seed()
    }
    @After fun close() { db.close() }
    private suspend fun disease(): DiseaseDomainModel {
        val d = DiseaseDomainModel(0,null,"Custom","notes","","","")
        return d.copy(diseaseId = repo.createDisease(d))
    }
    private suspend fun symptom(): SymptomDomainModel {
        val s = SymptomDomainModel(0,null,"Sign","Leaf",PhenologicalStage.LEAF_DEVELOPMENT,"")
        return s.copy(symptomId = repo.createSymptom(s))
    }
    private fun failed(result: Result<Unit,CatalogueError>) = assertIs<Result.Error<CatalogueError>>(result).error.reason
    @Test fun staleDiseaseSaveAndDeleteCannotOverwriteANewerEdit(): Unit = runBlocking {
        val old = disease()
        assertTrue(repo.updateDisease(old.copy(description = "newer")))
        assertEquals(CatalogueFailure.Conflict,failed(manage(first.userId,CatalogueChange.SaveDisease(old.copy(name = "stale"),old))))
        assertEquals(CatalogueFailure.Conflict,failed(manage(first.userId,CatalogueChange.DeleteDisease(old))))
        assertEquals("newer",repo.getDisease(old.diseaseId)?.description)
    }
    @Test fun staleSymptomSaveIsRejected(): Unit = runBlocking {
        val old = symptom()
        assertTrue(repo.updateSymptom(old.copy(notes = "newer")))
        assertEquals(CatalogueFailure.Conflict,failed(manage(first.userId,CatalogueChange.SaveSymptom(old.copy(name = "stale"),old))))
        assertEquals("newer",repo.observeSymptoms().first().single().notes)
    }
    @Test fun linkUnlinkAndReferenceAwareDeletionUseOneOwnedGraph(): Unit = runBlocking {
        val d = disease(); val s = symptom()
        assertIs<Result.Success<Unit>>(manage(first.userId,CatalogueChange.SetLink(d,s,false,true)))
        assertEquals(listOf(CatalogueLink(d.diseaseId,s.symptomId)),repo.observeCatalogue().first().links)
        assertEquals(CatalogueFailure.InUse,failed(manage(first.userId,CatalogueChange.DeleteDisease(d))))
        assertEquals(CatalogueFailure.InUse,failed(manage(first.userId,CatalogueChange.DeleteSymptom(s))))
        assertEquals(CatalogueFailure.Conflict,failed(manage(first.userId,CatalogueChange.SetLink(d,s,false,true))))
        assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(db).capture(first.userId,100))
        assertIs<Result.Success<Unit>>(manage(first.userId,CatalogueChange.SetLink(d,s,true,false)))
        assertIs<Result.Success<Unit>>(manage(first.userId,CatalogueChange.DeleteSymptom(s)))
        assertIs<Result.Success<Unit>>(manage(first.userId,CatalogueChange.DeleteDisease(d)))
    }
    @Test fun anotherAccountCannotLinkOrEditAnOwnedEntry(): Unit = runBlocking {
        val d = disease(); user.value = second; val s = symptom()
        assertEquals(CatalogueFailure.Conflict,failed(manage(second.userId,CatalogueChange.SetLink(d,s,false,true))))
        assertEquals(CatalogueFailure.NotAllowed,failed(manage(first.userId,CatalogueChange.DeleteDisease(d))))
        assertTrue(repo.observeCatalogue().first().links.isEmpty())
    }
    @Test fun builtinDiseaseLinksAndEditsRemainProtected(): Unit = runBlocking {
        val builtIn = repo.observeDiseases().first().first(); val s = symptom()
        assertEquals(CatalogueFailure.Protected,failed(manage(first.userId,CatalogueChange.SetLink(builtIn,s,false,true))))
        assertEquals(CatalogueFailure.Protected,failed(manage(first.userId,CatalogueChange.DeleteDisease(builtIn))))
    }
    @Test fun logoutDeniesPendingRouteAndHidesAllData(): Unit = runBlocking {
        val d = disease(); user.value = null
        assertEquals(CatalogueFailure.NotAllowed,failed(manage(first.userId,CatalogueChange.DeleteDisease(d))))
        assertTrue(repo.observeCatalogue().first().diseases.isEmpty())
    }
}

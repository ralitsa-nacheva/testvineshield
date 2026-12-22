package com.rncoding.testvineshield.core.data.local.database.daos

import androidx.room.Room
import androidx.room.useWriterConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.local.database.*
import com.rncoding.testvineshield.core.data.local.database.entities.*
import com.rncoding.testvineshield.core.data.local.database.seed.DiseaseCatalogueSeeder
import com.rncoding.testvineshield.core.data.repository.CatalogueSymptomRepositoryImpl
import com.rncoding.testvineshield.core.data.backup.BackupSnapshotRepositoryImpl
import com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserSource
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.*
import com.rncoding.testvineshield.core.domain.backup.OwnedBackupSnapshot
import com.rncoding.testvineshield.core.domain.error.Result
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class OccurrenceHistoryIntegrationTest {
    private lateinit var db: VineshieldDatabase
    private lateinit var writer: CatalogueSymptomRepositoryImpl
    private var user: UserDomainModel? = null
    private var vineyard = 0L; private var block = 0L; private var disease = 0L; private var symptom = 0L; private var occurrence = 0L
    private val firstDate = LocalDate(2026,1,2)
    private val secondDate = LocalDate(2026,1,3)
    @Before fun prepare(): Unit = runBlocking {
        db = buildVineshieldDatabase(Room.inMemoryDatabaseBuilder<VineshieldDatabase>(InstrumentationRegistry.getInstrumentation().targetContext))
        val id = db.userDao().insertUser(UserEntity(email="owner@example.invalid",passwordHash="hash",passwordSalt="salt"))
        user = UserDomainModel(id,"owner@example.invalid")
        writer = CatalogueSymptomRepositoryImpl(db,object : AuthenticatedUserSource {
            override fun currentUserOrNull() = user
            override fun observeUser(): Flow<UserDomainModel?> = flowOf(user)
        },com.rncoding.testvineshield.core.data.disease_risk.riskTestSessionManager(id),
            com.rncoding.testvineshield.core.data.time.SystemAppClock(),
            com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskEvaluationCoordinator())
        vineyard = db.vineyardDao().insertVineyard(VineyardEntity(userId=id,name="Vineyard",size=1.0,country="BG",city="",latitude=42.0,longitude=24.0,timeZone="Europe/Sofia",elevation=null,sortOrder=0,createdAt=firstDate,updatedAt=firstDate))
        block = db.blockDao().insertBlock(BlockEntity(0,vineyard,"Block",null,"","","",null,null,null,null))
        val workspace = assertNotNull(db.workspaceCatalogueDao().workspaceForOwner(id))
        disease = db.workspaceCatalogueDao().insertDisease(DiseaseEntity(0,null,"Custom", "","","","",workspaceId=workspace))
        symptom = db.workspaceCatalogueDao().insertSymptom(SymptomEntity(0,null,"Custom sign","Leaf",PhenologicalStage.LEAF_DEVELOPMENT,"",workspaceId=workspace))
        db.workspaceCatalogueDao().insertOwnedLink(id,disease,symptom)
        occurrence = assertNotNull(db.diseaseOccurrenceDao().insertOwnedBlockOccurrence(id,DiseaseOccurrenceEntity(0,disease,vineyard,block,firstDate,20,DiseaseOccurrenceStatus.ACTIVE,null,100,100,null)))
    }
    @After fun close() { db.close() }
    private fun parent() = BlockDiseaseObservation(occurrence,"Custom",firstDate,20,DiseaseOccurrenceStatus.ACTIVE,null,null,100,null,diseaseId=disease,isPredefined=false)
    private suspend fun records() = db.diseaseOccurrenceDao().observeOwnedCatalogueSymptoms(user!!.userId,vineyard,block).first()
    @Test fun customOccurrenceAndTwoDatesRoundTripIntoCompleteBackup(): Unit = runBlocking {
        val id = user!!.userId
        assertIs<Result.Success<Unit>>(writer.save(id,vineyard,block,parent(),symptom,null,firstDate,"first"))
        assertIs<Result.Success<Unit>>(writer.save(id,vineyard,block,parent(),symptom,null,secondDate,"later"))
        assertEquals(listOf(secondDate,firstDate),records().map { it.observedOn })
        val snapshot = assertIs<Result.Success<OwnedBackupSnapshot>>(BackupSnapshotRepositoryImpl(db).capture(id,100)).data
        assertEquals(7,snapshot.payloadVersion); assertEquals(20,snapshot.sourceRoomVersion)
        assertEquals(2,snapshot.tables.single { it.name == "occurrence_symptom_cross_ref" }.rows.size)
        assertEquals(disease,db.diseaseOccurrenceDao().observeOwnedBlockOccurrences(id,vineyard,block).first().single().diseaseId)
    }
    @Test fun duplicateDateAndDateCollisionNeverOverwriteExistingNotes(): Unit = runBlocking {
        val id = user!!.userId
        writer.save(id,vineyard,block,parent(),symptom,null,firstDate,"first")
        writer.save(id,vineyard,block,parent(),symptom,null,secondDate,"later")
        assertIs<Result.Error<*>>(writer.save(id,vineyard,block,parent(),symptom,null,firstDate,"overwrite"))
        val original = records().single { it.observedOn == firstDate }
        assertIs<Result.Error<*>>(writer.save(id,vineyard,block,parent(),symptom,original,secondDate,"collision"))
        assertEquals(setOf("first","later"),records().map { it.notes }.toSet())
    }
    @Test fun unlinkedHistoryCanBeCorrectedAndRemovingOneDateKeepsTheOther(): Unit = runBlocking {
        val id = user!!.userId
        writer.save(id,vineyard,block,parent(),symptom,null,firstDate,"first")
        writer.save(id,vineyard,block,parent(),symptom,null,secondDate,"later")
        db.workspaceCatalogueDao().deleteOwnedLink(id,disease,symptom)
        val original = records().single { it.observedOn == firstDate }
        assertIs<Result.Success<Unit>>(writer.save(id,vineyard,block,parent(),symptom,original,firstDate,"corrected"))
        assertIs<Result.Error<*>>(writer.remove(id,vineyard,block,parent(),original))
        assertIs<Result.Success<Unit>>(writer.remove(id,vineyard,block,parent(),records().single { it.observedOn == firstDate }))
        assertEquals(secondDate,records().single().observedOn)
        assertIs<Result.Error<*>>(writer.save(id,vineyard,block,parent(),symptom,null,LocalDate(2026,1,4),"unlinked"))
    }
    @Test fun logoutAndOtherAccountCannotWriteOrSeeTheCustomNotebook(): Unit = runBlocking {
        val id = user!!.userId
        user = null
        assertIs<Result.Error<*>>(writer.save(id,vineyard,block,parent(),symptom,null,firstDate,"private"))
        val other = db.userDao().insertUser(UserEntity(email="other@example.invalid",passwordHash="hash",passwordSalt="salt"))
        user = UserDomainModel(other,"other@example.invalid")
        assertIs<Result.Error<*>>(writer.save(other,vineyard,block,parent(),symptom,null,firstDate,"private"))
        assertTrue(db.diseaseOccurrenceDao().observeOwnedBlockOccurrences(other,vineyard,block).first().isEmpty())
        assertNull(db.diseaseOccurrenceDao().insertOwnedBlockOccurrence(other,DiseaseOccurrenceEntity(0,disease,vineyard,block,firstDate,20,DiseaseOccurrenceStatus.ACTIVE,null,100,100,null)))
    }
    @Test fun customOccurrenceStatusAndCompletedTreatmentLinkAreOwned(): Unit = runBlocking {
        val id = user!!.userId
        db.useWriterConnection { connection ->
            connection.usePrepared("""INSERT INTO activity(activity_id,vineyard_id,block_id,activity_type,activity_description,season,priority,status,planned_at,completed_at,created_at,updated_at)
                VALUES(700,?1,?2,'spray','treatment','2026','medium','completed','2026-01-02','2026-01-03',1,1)""") {
                it.bindLong(1,vineyard);it.bindLong(2,block);it.step()
            }
        }
        assertTrue(db.diseaseOccurrenceDao().linkOwnedCompletedActivity(id,vineyard,block,occurrence,100,700,secondDate,secondDate))
        assertEquals(700L,db.diseaseOccurrenceDao().observeOwnedOccurrenceActivityLinks(id,vineyard,block).first().single().activityId)
        assertEquals(1,db.diseaseOccurrenceDao().updateOwnedBlockOccurrenceStatus(id,vineyard,block,occurrence,100,DiseaseOccurrenceStatus.RESOLVED,secondDate,200))
        assertIs<Result.Error<*>>(writer.save(id,vineyard,block,parent(),symptom,null,firstDate,"stale"))
    }
    @Test fun builtInReferenceKeepsBothDatesAndUnchangedModelEvidence(): Unit = runBlocking {
        val id = user!!.userId
        DiseaseCatalogueSeeder(db).seed()
        val builtIn = assertNotNull(db.diseaseDao().getDiseaseByCode("grape_downy_mildew"))
        val parentId = assertNotNull(db.diseaseOccurrenceDao().insertOwnedBlockOccurrence(id,DiseaseOccurrenceEntity(0,builtIn.diseaseId,vineyard,block,firstDate,20,DiseaseOccurrenceStatus.ACTIVE,null,100,100,null)))
        val dao = db.diseaseOccurrenceDao()
        assertTrue(dao.recordOwnedReferenceSymptom(id,vineyard,block,parentId,100,firstDate,"first",ReferenceSymptom.LEAF_OIL_SPOT))
        assertTrue(dao.recordOwnedReferenceSymptom(id,vineyard,block,parentId,100,secondDate,"later",ReferenceSymptom.LEAF_OIL_SPOT))
        assertFalse(dao.recordOwnedReferenceSymptom(id,vineyard,block,parentId,100,secondDate,"duplicate",ReferenceSymptom.LEAF_OIL_SPOT))
        assertEquals(listOf(secondDate,firstDate),dao.getRiskSymptomsForOccurrence(parentId).map { it.observedAt })
    }
}

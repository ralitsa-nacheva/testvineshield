package com.rncoding.testvineshield.core.data.repository

import com.rncoding.testvineshield.core.data.disease_risk.alerts.*
import com.rncoding.testvineshield.core.data.local.database.daos.DiseaseOccurrenceDao
import com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.error.Result
import io.mockk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlin.test.*

class OccurrenceRepositoryBoundaryTest {
    private val dao=mockk<DiseaseOccurrenceDao>()
    private val edits=mockk<OccurrenceContextWrites>()
    private val creates=mockk<OccurrenceCreationWrites>()
    private val symptoms=mockk<SymptomContextWrites>()
    private val repository=DiseaseRepositoryImpl(mockk(),dao,mockk(),mockk(),mockk(),mockk(),mockk(),mockk(),mockk(),edits,creates,symptoms)
    private val date=LocalDate(2026,12,1)
    private suspend fun invoke(status:Boolean):Result<Boolean,AppError> = if(status)
        repository.updateOwnedBlockOccurrenceStatus(1,2,3,7,100,DiseaseOccurrenceStatus.MONITORING,null,200)
        else repository.updateOwnedBlockOccurrenceDetails(1,2,3,7,100,date,60,"edited",200)

    @Test fun bothEditsUseGuardedBoundary():Unit=runBlocking {
        coEvery {edits.update(any())} returns 1
        for(status in listOf(true,false))assertEquals(Result.Success(true),invoke(status))
        coVerify(exactly=1) {edits.update(OccurrenceContextEdit.Status(OccurrenceEditScope(1,2,3,7,100,200),DiseaseOccurrenceStatus.MONITORING,null))}
        coVerify(exactly=1) {edits.update(OccurrenceContextEdit.Details(OccurrenceEditScope(1,2,3,7,100,200),date,60,"edited"))}
        confirmVerified(dao)
    }
    @Test fun staleOrUnavailableRowsKeepFalseOutcome():Unit=runBlocking {
        coEvery {edits.update(any())} returns 0
        for(status in listOf(true,false))assertEquals(Result.Success(false),invoke(status))
    }
    @Test fun lostAuthorityIsTypedForBothEdits():Unit=runBlocking {
        coEvery {edits.update(any())} throws OccurrenceContextAuthorityUnavailable()
        for(status in listOf(true,false))assertEquals(Result.Error(AuthError.NoActiveSession),invoke(status))
    }
    @Test fun databaseCauseAndUpdateOperationArePreserved():Unit=runBlocking {
        val cause=IllegalStateException("controlled update failure")
        coEvery {edits.update(any())} throws cause
        for(status in listOf(true,false)) {
            val failure=assertIs<DatabaseError.Unknown>(assertIs<Result.Error<*>>(invoke(status)).error)
            assertEquals(DatabaseError.Operation.UPDATE,failure.operation);assertSame(cause,failure.cause)
        }
    }
    @Test fun cancellationPropagatesForBothEdits():Unit=runBlocking {
        coEvery {edits.update(any())} throws CancellationException("cancelled")
        for(status in listOf(true,false))assertFailsWith<CancellationException>{invoke(status)}
    }

    private fun newOccurrence()=com.rncoding.testvineshield.core.domain.datamodels.DiseaseOccurrenceDomainModel(0,4,2,3,date,50,DiseaseOccurrenceStatus.ACTIVE,null,100,100,"created")
    @Test fun creationUsesGuardedInsertBoundary():Unit=runBlocking {
        val value=newOccurrence();coEvery {creates.create(1,value)} returns 8L
        assertEquals(Result.Success(8L),repository.createOwnedBlockOccurrence(1,value))
        coVerify(exactly=1) {creates.create(1,value)};confirmVerified(dao)
    }
    @Test fun creationUnavailableScopeRemainsNull():Unit=runBlocking {
        coEvery {creates.create(any(),any())} returns null
        assertEquals(Result.Success(null),repository.createOwnedBlockOccurrence(1,newOccurrence()))
    }
    @Test fun creationLostAuthorityIsTyped():Unit=runBlocking {
        coEvery {creates.create(any(),any())} throws OccurrenceContextAuthorityUnavailable()
        assertEquals(Result.Error(AuthError.NoActiveSession),repository.createOwnedBlockOccurrence(1,newOccurrence()))
    }
    @Test fun creationFailureRetainsInsertCause():Unit=runBlocking {
        val cause=IllegalStateException("controlled insertion failure")
        coEvery {creates.create(any(),any())} throws cause
        val error=assertIs<DatabaseError.Unknown>(assertIs<Result.Error<*>>(repository.createOwnedBlockOccurrence(1,newOccurrence())).error)
        assertEquals(DatabaseError.Operation.INSERT,error.operation);assertSame(cause,error.cause)
    }
    @Test fun creationCancellationPropagates():Unit=runBlocking {
        coEvery {creates.create(any(),any())} throws CancellationException("cancelled")
        assertFailsWith<CancellationException>{repository.createOwnedBlockOccurrence(1,newOccurrence())}
    }
}

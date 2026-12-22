package com.rncoding.testvineshield.core.domain.usecases.disease

import com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserProvider
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.repository.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import io.mockk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlin.test.*

class OccurrenceEditOutcomeTest {
    private val users=mockk<AuthenticatedUserProvider>()
    private val vineyards=mockk<VineyardRepository>()
    private val diseases=mockk<DiseaseRepository>()
    private val clock=mockk<AppClock>()
    private val date=LocalDate(2026,12,1)
    private val observation=BlockDiseaseObservation(7,"Disease",date,50,DiseaseOccurrenceStatus.ACTIVE,"original",null,100,"fixture")
    init {
        every {users.currentUserOrNull()} returns UserDomainModel(1,"owner@example.invalid")
        every {clock.nowMillis()} returns 1_798_761_600_000L
        val vineyard=mockk<VineyardDomainModel>();every {vineyard.timeZone} returns "UTC"
        coEvery {vineyards.getVineyard(1,2)} returns Result.Success(vineyard)
    }
    private fun outcome(value:Result<Boolean,AppError>) {
        coEvery {diseases.updateOwnedBlockOccurrenceStatus(any(),any(),any(),any(),any(),any(),any(),any())} returns value
        coEvery {diseases.updateOwnedBlockOccurrenceDetails(any(),any(),any(),any(),any(),any(),any(),any(),any())} returns value
    }
    private suspend fun invoke(status:Boolean):Result<Unit,AppError> = if(status)
        ChangeDiseaseOccurrenceStatusUseCase(users,vineyards,diseases,clock)(1,2,3,observation,DiseaseOccurrenceStatus.MONITORING)
        else EditDiseaseOccurrenceDetailsUseCase(users,vineyards,diseases,clock)(1,2,3,observation,date,60," edited ")

    @Test fun successfulEditsPreserveExpectedRevisionAndNormalization():Unit=runBlocking {
        outcome(Result.Success(true))
        for(status in listOf(true,false))assertEquals(Result.Success(Unit),invoke(status))
        coVerify(exactly=1) {diseases.updateOwnedBlockOccurrenceStatus(1,2,3,7,100,DiseaseOccurrenceStatus.MONITORING,null,1_798_761_600_000L)}
        coVerify(exactly=1) {diseases.updateOwnedBlockOccurrenceDetails(1,2,3,7,100,date,60,"edited",1_798_761_600_000L)}
    }
    @Test fun staleEditsKeepObservationChangedReason():Unit=runBlocking {
        outcome(Result.Success(false))
        for(status in listOf(true,false))assertEquals(DiseaseValidationReason.ObservationChanged,assertIs<DiseaseError.InvalidInput>(assertIs<Result.Error<*>>(invoke(status)).error).reason)
    }
    @Test fun lostAuthorityRemainsAnAuthError():Unit=runBlocking {
        outcome(Result.Error(AuthError.NoActiveSession))
        for(status in listOf(true,false))assertEquals(Result.Error(AuthError.NoActiveSession),invoke(status))
    }
    @Test fun typedDatabaseFailureIsPreserved():Unit=runBlocking {
        val failure=DatabaseError.Unknown(DatabaseError.Operation.UPDATE,IllegalStateException("controlled"));outcome(Result.Error(failure))
        for(status in listOf(true,false))assertSame(failure,assertIs<Result.Error<*>>(invoke(status)).error)
    }
    @Test fun cancellationIsNotConvertedToAnError():Unit=runBlocking {
        coEvery {diseases.updateOwnedBlockOccurrenceStatus(any(),any(),any(),any(),any(),any(),any(),any())} throws CancellationException("cancelled")
        coEvery {diseases.updateOwnedBlockOccurrenceDetails(any(),any(),any(),any(),any(),any(),any(),any(),any())} throws CancellationException("cancelled")
        for(status in listOf(true,false))assertFailsWith<CancellationException>{invoke(status)}
    }
}

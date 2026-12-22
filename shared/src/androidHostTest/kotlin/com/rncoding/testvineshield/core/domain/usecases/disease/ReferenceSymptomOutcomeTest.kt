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

class ReferenceSymptomOutcomeTest {
    private val users=mockk<AuthenticatedUserProvider>()
    private val vineyards=mockk<VineyardRepository>()
    private val diseases=mockk<DiseaseRepository>()
    private val clock=mockk<AppClock>()
    private val date=LocalDate(2026,12,1)
    private val kind=ReferenceSymptom.LEAF_OIL_SPOT
    private val existing=ObservedReferenceSymptom(8,kind,date,"old")
    private val observation=BlockDiseaseObservation(7,"Downy",date,50,DiseaseOccurrenceStatus.ACTIVE,null,null,100,kind.diseaseCode,listOf(existing))
    private val useCase=RecordReferenceSymptomUseCase(users,vineyards,diseases,clock)
    init {
        every {users.currentUserOrNull()} returns UserDomainModel(1,"owner@example.invalid")
        every {clock.nowMillis()} returns 1_798_761_600_000L
        val vineyard=mockk<VineyardDomainModel>();every {vineyard.timeZone} returns "UTC"
        coEvery {vineyards.getVineyard(1,2)} returns Result.Success(vineyard)
    }
    private fun outcome(value:Result<Boolean,AppError>) {
        coEvery {diseases.recordOwnedReferenceSymptom(any(),any(),any(),any(),any(),any(),any(),any())} returns value
        coEvery {diseases.updateOwnedReferenceSymptom(any(),any(),any(),any(),any(),any(),any(),any(),any(),any())} returns value
        coEvery {diseases.removeOwnedReferenceSymptom(any(),any(),any(),any(),any(),any(),any(),any())} returns value
    }
    private suspend fun invoke(action:Int)=when(action) {
        0 ->useCase(1,2,3,observation,kind,null,date," new ")
        1 ->useCase(1,2,3,observation,kind,existing,date," new ")
        else ->useCase.remove(1,2,3,observation,existing)
    }
    @Test fun threeSuccessPathsAndNormalization():Unit=runBlocking {
        outcome(Result.Success(true));for(action in 0..2)assertEquals(Result.Success(Unit),invoke(action))
        coVerify(exactly=1){diseases.recordOwnedReferenceSymptom(1,2,3,7,100,date,"new",kind)}
        coVerify(exactly=1){diseases.updateOwnedReferenceSymptom(1,2,3,7,100,8,date,"old",date,"new")}
        coVerify(exactly=1){diseases.removeOwnedReferenceSymptom(1,2,3,7,100,8,date,"old")}
    }
    @Test fun conflictsRetainExistingReason():Unit=runBlocking {
        outcome(Result.Success(false));for(action in 0..2)assertEquals(DiseaseValidationReason.SymptomChanged,assertIs<DiseaseError.InvalidInput>(assertIs<Result.Error<*>>(invoke(action)).error).reason)
    }
    @Test fun authorityErrorsRemainTyped():Unit=runBlocking {
        outcome(Result.Error(AuthError.NoActiveSession));for(action in 0..2)assertEquals(Result.Error(AuthError.NoActiveSession),invoke(action))
    }
    @Test fun otherTypedFailuresKeepIdentity():Unit=runBlocking {
        val failure=UnexpectedError(IllegalStateException("controlled"));outcome(Result.Error(failure))
        for(action in 0..2)assertSame(failure,assertIs<Result.Error<*>>(invoke(action)).error)
    }
    @Test fun cancellationPropagates():Unit=runBlocking {
        coEvery {diseases.recordOwnedReferenceSymptom(any(),any(),any(),any(),any(),any(),any(),any())} throws CancellationException("cancelled")
        assertFailsWith<CancellationException>{invoke(0)}
    }
}

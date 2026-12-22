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

class OccurrenceCreationOutcomeTest {
    private val users=mockk<AuthenticatedUserProvider>()
    private val vineyards=mockk<VineyardRepository>()
    private val diseases=mockk<DiseaseRepository>()
    private val clock=mockk<AppClock>()
    private val date=LocalDate(2026,12,1)
    private val useCase=CreateDiseaseOccurrenceUseCase(users,vineyards,diseases,clock)
    init {
        every {users.currentUserOrNull()} returns UserDomainModel(1,"owner@example.invalid")
        every {clock.nowMillis()} returns 1_798_761_600_000L
        val vineyard=mockk<VineyardDomainModel>();every {vineyard.timeZone} returns "UTC"
        coEvery {vineyards.getVineyard(1,2)} returns Result.Success(vineyard)
    }
    @Test fun creationReturnsIdentityAndNormalizesFields():Unit=runBlocking {
        val saved=slot<DiseaseOccurrenceDomainModel>()
        coEvery {diseases.createOwnedBlockOccurrence(1,capture(saved))} returns Result.Success(8L)
        assertEquals(Result.Success(8L),useCase(1,2,3,4,date,50," created "))
        assertEquals(DiseaseOccurrenceDomainModel(0,4,2,3,date,50,DiseaseOccurrenceStatus.ACTIVE,null,1_798_761_600_000L,1_798_761_600_000L,"created"),saved.captured)
    }
    @Test fun unavailableScopePreservesExistingReason():Unit=runBlocking {
        coEvery {diseases.createOwnedBlockOccurrence(any(),any())} returns Result.Success(null)
        val error=assertIs<DiseaseError.InvalidInput>(assertIs<Result.Error<*>>(useCase(1,2,3,4,date,50,"created")).error)
        assertEquals(DiseaseValidationReason.ScopeUnavailable,error.reason)
    }
    @Test fun lostAuthorityRemainsAnAuthError():Unit=runBlocking {
        coEvery {diseases.createOwnedBlockOccurrence(any(),any())} returns Result.Error(AuthError.NoActiveSession)
        assertEquals(Result.Error(AuthError.NoActiveSession),useCase(1,2,3,4,date,50,"created"))
    }
    @Test fun typedDatabaseFailureIsPreserved():Unit=runBlocking {
        val failure=DatabaseError.Unknown(DatabaseError.Operation.INSERT,IllegalStateException("controlled"))
        coEvery {diseases.createOwnedBlockOccurrence(any(),any())} returns Result.Error(failure)
        assertSame(failure,assertIs<Result.Error<*>>(useCase(1,2,3,4,date,50,"created")).error)
    }
    @Test fun cancellationIsNotConvertedToAnError():Unit=runBlocking {
        coEvery {diseases.createOwnedBlockOccurrence(any(),any())} throws CancellationException("cancelled")
        assertFailsWith<CancellationException>{useCase(1,2,3,4,date,50,"created")}
    }
}

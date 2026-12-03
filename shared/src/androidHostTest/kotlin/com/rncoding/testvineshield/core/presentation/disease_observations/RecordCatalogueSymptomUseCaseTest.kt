package com.rncoding.testvineshield.core.presentation.disease_observations

import com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserProvider
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.DiseaseOccurrenceStatus
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.repository.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import com.rncoding.testvineshield.core.domain.usecases.disease.RecordCatalogueSymptomUseCase
import io.mockk.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.time.Instant
import org.junit.Before
import org.junit.Test
import kotlin.test.*

class RecordCatalogueSymptomUseCaseTest {
    private val users = mockk<AuthenticatedUserProvider>()
    private val vineyards = mockk<VineyardRepository>()
    private val repository = mockk<CatalogueSymptomRepository>()
    private val clock = mockk<AppClock>()
    private val day = LocalDate(2026,1,3)
    private val parent = BlockDiseaseObservation(50,"Custom",day,20,DiseaseOccurrenceStatus.ACTIVE,null,null,100,null,diseaseId=30,isPredefined=false)
    private val useCase = RecordCatalogueSymptomUseCase(users,vineyards,repository,clock)
    @Before fun prepare() {
        every { users.currentUserOrNull() } returns UserDomainModel(1,"owner@example.invalid")
        every { clock.nowMillis() } returns Instant.parse("2026-01-03T10:00:00Z").toEpochMilliseconds()
        coEvery { vineyards.getVineyard(1,10) } returns Result.Success(VineyardDomainModel(10,1,"V",1.0,"BG","",42.0,24.0,"Europe/Sofia",null,0,day,day))
        coEvery { repository.save(any(),any(),any(),any(),any(),any(),any(),any()) } returns Result.Success(Unit)
    }
    @Test fun futureDateNeverReachesPersistence() = runTest {
        val result = useCase(1,10,20,parent,40,null,LocalDate(2026,1,4),"")
        assertEquals(DiseaseValidationReason.ObservationFuture,assertIs<DiseaseError.InvalidInput>(assertIs<Result.Error<*>>(result).error).reason)
        coVerify(exactly=0) { repository.save(any(),any(),any(),any(),any(),any(),any(),any()) }
    }
    @Test fun normalizesNotesWithoutChangingTheDatedOriginal() = runTest {
        val old = RecordedCatalogueSymptom(50,40,"Sign",day,"before")
        assertIs<Result.Success<Unit>>(useCase(1,10,20,parent,40,old,day," after "))
        coVerify { repository.save(1,10,20,parent,40,old,day,"after") }
    }
    @Test fun unauthenticatedAndOversizedInputsCannotWrite() = runTest {
        useCase(1,10,20,parent,40,null,day,"x".repeat(4001))
        every { users.currentUserOrNull() } returns null
        assertIs<Result.Error<*>>(useCase(1,10,20,parent,40,null,day,""))
        coVerify(exactly=0) { repository.save(any(),any(),any(),any(),any(),any(),any(),any()) }
    }
}

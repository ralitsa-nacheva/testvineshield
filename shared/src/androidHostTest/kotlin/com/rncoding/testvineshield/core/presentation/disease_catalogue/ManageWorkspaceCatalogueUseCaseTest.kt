package com.rncoding.testvineshield.core.presentation.disease_catalogue

import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.PhenologicalStage
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.repository.WorkspaceCatalogueRepository
import com.rncoding.testvineshield.core.domain.usecases.disease.ManageWorkspaceCatalogueUseCase
import io.mockk.*
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.*

class ManageWorkspaceCatalogueUseCaseTest {
    private val repo = mockk<WorkspaceCatalogueRepository>()
    private val manage = ManageWorkspaceCatalogueUseCase(repo)
    private fun d() = DiseaseDomainModel(0,null,"  Name  "," description ","","","")
    @Test fun normalizesWithoutChangingOriginalSnapshot() = runTest {
        coEvery { repo.applyChange(any(),any()) } returns Result.Success(Unit)
        manage(1,CatalogueChange.SaveDisease(d(),null))
        coVerify { repo.applyChange(1,CatalogueChange.SaveDisease(d().copy(name="Name",description="description"),null)) }
    }
    @Test fun blankAndOversizedFieldsNeverReachRepository() = runTest {
        val a = manage(1,CatalogueChange.SaveDisease(d().copy(name=" "),null))
        val b = manage(1,CatalogueChange.SaveDisease(d().copy(description="x".repeat(10001)),null))
        assertEquals(CatalogueFailure.NameRequired,assertIs<Result.Error<CatalogueError>>(a).error.reason)
        assertEquals(CatalogueFailure.TooLong,assertIs<Result.Error<CatalogueError>>(b).error.reason)
        coVerify(exactly=0) { repo.applyChange(any(),any()) }
    }
    @Test fun reservedSymptomCodeCannotBecomeACustomReference() = runTest {
        val s = SymptomDomainModel(0,ReferenceSymptom.LEAF_OIL_SPOT.code,"Sign","Leaf",PhenologicalStage.LEAF_DEVELOPMENT,"")
        val result = manage(1,CatalogueChange.SaveSymptom(s,null))
        assertEquals(CatalogueFailure.ReservedCode,assertIs<Result.Error<CatalogueError>>(result).error.reason)
        coVerify(exactly=0) { repo.applyChange(any(),any()) }
    }
}

package com.rncoding.testvineshield.core.presentation.disease_catalogue

import androidx.lifecycle.ViewModelStore
import com.rncoding.testvineshield.core.domain.auth.AuthenticatedUserSource
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.repository.WorkspaceCatalogueRepository
import com.rncoding.testvineshield.core.domain.usecases.disease.ManageWorkspaceCatalogueUseCase
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceCatalogueViewModelTest {
    private val repo = mockk<WorkspaceCatalogueRepository>()
    private val auth = MutableStateFlow<UserDomainModel?>(UserDomainModel(1,"one@example.invalid"))
    private val data = WorkspaceCatalogue(listOf(DiseaseDomainModel(5,null,"Custom","","","","")),emptyList(),emptyList(),LegacyCatalogueSummary(0,0,1))
    private lateinit var store: ViewModelStore
    private lateinit var dispatcher: TestDispatcher
    @Before fun prepare() {
        dispatcher = StandardTestDispatcher(); Dispatchers.setMain(dispatcher); store = ViewModelStore()
        every { repo.observeCatalogue() } returns flowOf(data)
        coEvery { repo.applyChange(any(),any()) } returns Result.Success(Unit)
    }
    @After fun close() { try { store.clear(); dispatcher.scheduler.advanceUntilIdle() } finally { Dispatchers.resetMain() } }
    private fun vm() = WorkspaceCatalogueViewModel(1,repo,ManageWorkspaceCatalogueUseCase(repo),object : AuthenticatedUserSource {
        override fun currentUserOrNull() = auth.value
        override fun observeUser(): Flow<UserDomainModel?> = auth
    }).also { store.put("manager",it) }
    @Test fun validationRetainsDraftAndDoesNotCallPersistence() = runTest {
        val v = vm(); advanceUntilIdle(); v.newDisease(); v.save(); advanceUntilIdle()
        assertEquals(CatalogueFailure.NameRequired,v.state.value.issue)
        assertNotNull(v.state.value.draft)
        coVerify(exactly = 0) { repo.applyChange(any(),any()) }
    }
    @Test fun successfulSaveClosesFormAndDuplicateTapIsBlocked() = runTest {
        val gate = CompletableDeferred<Unit>()
        coEvery { repo.applyChange(any(),any()) } coAnswers { gate.await(); Result.Success(Unit) }
        val v = vm(); advanceUntilIdle(); v.newDisease(); v.diseaseField(0,"New"); v.save(); v.save()
        runCurrent(); assertTrue(v.state.value.busy)
        gate.complete(Unit); advanceUntilIdle()
        coVerify(exactly = 1) { repo.applyChange(1,any()) }
        assertNull(v.state.value.draft); assertTrue(v.state.value.saved)
    }
    @Test fun conflictKeepsOriginalAndEditedDraftForReview() = runTest {
        coEvery { repo.applyChange(any(),any()) } returns Result.Error(CatalogueError(CatalogueFailure.Conflict))
        val v = vm(); advanceUntilIdle(); v.editDisease(data.diseases.single()); v.diseaseField(0,"Edited"); v.save(); advanceUntilIdle()
        assertEquals(CatalogueFailure.Conflict,v.state.value.issue)
        val draft = assertIs<CatalogueDraft.Disease>(v.state.value.draft)
        assertEquals("Custom",draft.original?.name); assertEquals("Edited",draft.value.name)
    }
    @Test fun logoutClearsDraftAndCancelsInFlightMutation() = runTest {
        val gate = CompletableDeferred<Unit>()
        coEvery { repo.applyChange(any(),any()) } coAnswers { gate.await(); Result.Success(Unit) }
        val v = vm(); advanceUntilIdle(); v.newDisease(); v.diseaseField(0,"Private"); v.save(); runCurrent()
        auth.value = null; runCurrent(); gate.complete(Unit); advanceUntilIdle()
        assertNull(v.state.value.draft); assertNull(v.state.value.catalogue); assertFalse(v.state.value.saved)
        assertEquals(CatalogueFailure.NotAllowed,v.state.value.issue)
    }
    @Test fun cancelDialogPreservesOpenDraftUntilExplicitDiscard() = runTest {
        val v = vm(); advanceUntilIdle(); v.newSymptom(); v.symptomField(0,"Draft")
        v.requestDiscard(); assertTrue(v.state.value.discard); v.cancelDialog(); assertNotNull(v.state.value.draft)
        v.requestDiscard(); v.discard(); assertNull(v.state.value.draft)
    }

    @Test fun legacyReviewPreviewsContentsButCancelDoesNotAssignThem() = runTest {
        val summary = LegacyCatalogueSummary(1,0,1)
        every { repo.observeCatalogue() } returns flowOf(data.copy(legacy = summary))
        coEvery { repo.previewLegacy(1) } returns Result.Success(LegacyCataloguePreview(summary,data.diseases,emptyList()))
        val v = vm(); advanceUntilIdle(); v.requestLegacyAssignment(); advanceUntilIdle()
        assertEquals(data.diseases,v.state.value.legacyConfirmation?.diseases)
        v.cancelDialog(); assertNull(v.state.value.legacyConfirmation)
        coVerify(exactly = 0) { repo.applyChange(any(),any()) }
    }
    @Test fun multiAccountSummaryCannotRequestLegacyContents() = runTest {
        every { repo.observeCatalogue() } returns flowOf(data.copy(legacy = LegacyCatalogueSummary(1,0,2)))
        val v = vm(); advanceUntilIdle(); v.requestLegacyAssignment(); advanceUntilIdle()
        coVerify(exactly = 0) { repo.previewLegacy(any()) }
        assertNull(v.state.value.legacyConfirmation)
    }
}

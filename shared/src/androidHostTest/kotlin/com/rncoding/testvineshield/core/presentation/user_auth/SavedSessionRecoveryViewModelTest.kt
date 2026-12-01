package com.rncoding.testvineshield.core.presentation.user_auth

import androidx.lifecycle.ViewModelStore
import com.rncoding.testvineshield.core.domain.auth.*
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.repository.SecuritySettingsRepository
import com.rncoding.testvineshield.core.domain.security.LocalAuthenticator
import com.rncoding.testvineshield.core.domain.security.SessionManager
import com.rncoding.testvineshield.core.domain.time.AppClock
import io.mockk.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class SavedSessionRecoveryViewModelTest {
    private val coordinator = mockk<AuthSessionCoordinator>()
    private val observe = mockk<ObserveAuthStateUseCase>()
    private val failure = StorageError.ReadError()
    private val auth = MutableStateFlow<AuthState>(AuthState.Error(failure))
    private lateinit var store: ViewModelStore
    private lateinit var dispatcher: TestDispatcher

    @Before fun before() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        store = ViewModelStore()
        every { observe() } returns auth
        coEvery { coordinator.restoreSession() } returns Unit
    }
    @After fun after() {
        try { store.clear(); dispatcher.scheduler.advanceUntilIdle() }
        finally { Dispatchers.resetMain() }
    }
    private fun vm() = AuthViewModel(coordinator, observe, mockk<SessionManager>(),
        mockk<SecuritySettingsRepository>(), mockk<AppClock>(), mockk<LocalAuthenticator>())
        .also { store.put("auth", it) }

    @Test fun duplicateDiscardAndRetryAreBlockedDuringDeletion() = runTest {
        val gate = CompletableDeferred<Unit>()
        coEvery { coordinator.discardSavedSession(failure) } coAnswers { gate.await(); Result.Success(Unit) }
        val vm = vm(); runCurrent()
        vm.onEmailChanged("local@example.com"); vm.onPasswordChanged("sensitive")
        vm.discardSavedSession(failure); vm.discardSavedSession(failure); vm.retryRestoreSession()
        assertTrue(vm.uiState.value.isSubmitting)
        assertEquals("", vm.uiState.value.password)
        runCurrent()
        coVerify(exactly = 1) { coordinator.discardSavedSession(failure) }
        coVerify(exactly = 1) { coordinator.restoreSession() } // initial restore only
        gate.complete(Unit); advanceUntilIdle()
        assertEquals(AuthUiState(), vm.uiState.value)
    }

    @Test fun failedDeleteIsVisibleAndAllowsRetry() = runTest {
        val error = StorageError.DeleteError()
        coEvery { coordinator.discardSavedSession(failure) } returns Result.Error(error)
        val vm = vm(); runCurrent()
        vm.discardSavedSession(failure); advanceUntilIdle()
        assertSame(error, vm.uiState.value.operationError)
        assertFalse(vm.uiState.value.isSubmitting)
        vm.discardSavedSession(failure); advanceUntilIdle()
        coVerify(exactly = 2) { coordinator.discardSavedSession(failure) }
    }

    @Test fun changedOrUnrelatedErrorCannotDiscard() = runTest {
        val vm = vm(); runCurrent()
        vm.discardSavedSession(StorageError.ReadError())
        auth.value = AuthState.Error(StorageError.WriteError())
        vm.discardSavedSession(failure); advanceUntilIdle()
        coVerify(exactly = 0) { coordinator.discardSavedSession(any()) }
    }

    @Test fun retryAfterDeleteFailureClearsTheOperationError() = runTest {
        coEvery { coordinator.discardSavedSession(failure) } returns Result.Error(StorageError.DeleteError())
        val vm = vm(); runCurrent()
        vm.discardSavedSession(failure); advanceUntilIdle()
        assertNotNull(vm.uiState.value.operationError)
        vm.retryRestoreSession()
        assertNull(vm.uiState.value.operationError)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isSubmitting)
        coVerify(exactly = 2) { coordinator.restoreSession() }
    }
}

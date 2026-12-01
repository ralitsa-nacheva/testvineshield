
package com.rncoding.testvineshield.core.domain.auth

import com.rncoding.testvineshield.core.domain.datamodels.UserDomainModel
import com.rncoding.testvineshield.core.domain.error.AppError
import com.rncoding.testvineshield.core.domain.error.AuthError
import com.rncoding.testvineshield.core.domain.error.Result
import com.rncoding.testvineshield.core.domain.scheduler.WeatherHistoryBackgroundWorkCoordinator
import com.rncoding.testvineshield.core.domain.scheduler.WeatherHistoryRiskScheduler
import com.rncoding.testvineshield.core.domain.usecases.user.DeleteUserUseCase
import com.rncoding.testvineshield.core.domain.usecases.user.LoginUserUseCase
import com.rncoding.testvineshield.core.domain.usecases.user.LogoutUserUseCase
import com.rncoding.testvineshield.core.domain.usecases.user.RegisterUserUseCase
import com.rncoding.testvineshield.core.domain.usecases.user.RestoreSessionUseCase
import com.rncoding.testvineshield.core.domain.usecases.user.UnlockSessionUseCase
import com.rncoding.testvineshield.core.domain.usecases.user.UpdateUserUseCase

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.yield
import kotlinx.coroutines.CancellationException
import com.rncoding.testvineshield.core.domain.error.StorageError
import kotlin.test.assertSame
import kotlin.test.assertFailsWith

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class AuthSessionCoordinatorLogoutTest {

    private val restoreSessionUseCase =
        mockk<RestoreSessionUseCase>()

    private val unlockSessionUseCase =
        mockk<UnlockSessionUseCase>()

    private val loginUserUseCase =
        mockk<LoginUserUseCase>()

    private val registerUserUseCase =
        mockk<RegisterUserUseCase>()

    private val logoutUserUseCase =
        mockk<LogoutUserUseCase>()

    private val updateUserUseCase =
        mockk<UpdateUserUseCase>()

    private val deleteUserUseCase =
        mockk<DeleteUserUseCase>()

    private val backgroundWorkCoordinator =
        mockk<WeatherHistoryBackgroundWorkCoordinator>(relaxed = true)

    private val scheduler =
        mockk<WeatherHistoryRiskScheduler>(relaxed = true)

    private val user = UserDomainModel(
        userId = 1L,
        userEmail = "test@example.com"
    )

    private fun createCoordinator() = AuthSessionCoordinator(
        restoreSessionUseCase = restoreSessionUseCase,
        unlockSessionUseCase = unlockSessionUseCase,
        loginUserUseCase = loginUserUseCase,
        registerUserUseCase = registerUserUseCase,
        logoutUserUseCase = logoutUserUseCase,
        updateUserUseCase = updateUserUseCase,
        deleteUserUseCase = deleteUserUseCase,
        backgroundWorkCoordinator = backgroundWorkCoordinator,
        weatherHistoryRiskScheduler = scheduler
    )

    private suspend fun authenticate(
        coordinator: AuthSessionCoordinator
    ) {
        coEvery {
            loginUserUseCase(
                email = "test@example.com",
                password = "password123"
            )
        } returns Result.Success(user)

        val result = coordinator.login(
            email = "test@example.com",
            password = "password123"
        )

        assertIs<Result.Success<UserDomainModel>>(result)
        assertIs<AuthState.Authenticated>(coordinator.authState.value)
    }

    @Test
    fun successfulLogoutCancelsAllUserWork(): Unit = runBlocking {
        val coordinator = createCoordinator()
        authenticate(coordinator)

        coEvery {
            logoutUserUseCase()
        } returns Result.Success(Unit)

        val result = coordinator.logout()

        assertIs<Result.Success<Unit>>(result)

        val state =
            assertIs<AuthState.Unauthenticated>(
                coordinator.authState.value
            )

        assertEquals(
            AuthState.Unauthenticated.Reason.LoggedOut,
            state.reason
        )

        coVerify(exactly = 1) {
            logoutUserUseCase()
        }

        verify(exactly = 1) {
            scheduler.cancelAllForUser(userId = 1L)
        }
    }

    @Test
    fun failedLogoutPreservesAuthenticationAndDoesNotCancelWork(): Unit = runBlocking {
        val coordinator = createCoordinator()
        authenticate(coordinator)

        val logoutError: AppError = AuthError.NoActiveSession

        coEvery {
            logoutUserUseCase()
        } returns Result.Error(logoutError)

        val result = coordinator.logout()

        val error = assertIs<Result.Error<AppError>>(result)

        assertEquals(logoutError, error.error)

        val state =
            assertIs<AuthState.Authenticated>(
                coordinator.authState.value
            )

        assertEquals(1L, state.user.userId)

        verify(exactly = 0) {
            scheduler.cancelAllForUser(any())
        }
    }

    @Test
    fun schedulerFailureDoesNotChangeSuccessfulLogout(): Unit = runBlocking {
        val coordinator = createCoordinator()
        authenticate(coordinator)

        coEvery {
            logoutUserUseCase()
        } returns Result.Success(Unit)

        every {
            scheduler.cancelAllForUser(userId = 1L)
        } throws IllegalStateException("Cancellation failed")

        val result = coordinator.logout()

        assertIs<Result.Success<Unit>>(result)

        assertIs<AuthState.Unauthenticated>(
            coordinator.authState.value
        )

        verify(exactly = 1) {
            scheduler.cancelAllForUser(userId = 1L)
        }
    }

    @Test
    fun logoutWithoutAuthenticatedUserDoesNotCancelWork(): Unit = runBlocking {
        val coordinator = createCoordinator()

        // The initial state is AuthState.Loading.
        assertIs<AuthState.Loading>(
            coordinator.authState.value
        )

        coEvery {
            logoutUserUseCase()
        } returns Result.Success(Unit)

        val result = coordinator.logout()

        assertIs<Result.Success<Unit>>(result)

        assertIs<AuthState.Unauthenticated>(
            coordinator.authState.value
        )

        verify(exactly = 0) {
            scheduler.cancelAllForUser(any())
        }
    }

    @Test
    fun logoutCancelsOnlyThePreviouslyAuthenticatedUser(): Unit = runBlocking {
        val coordinator = createCoordinator()
        authenticate(coordinator)

        coEvery {
            logoutUserUseCase()
        } returns Result.Success(Unit)

        coordinator.logout()

        verify(exactly = 1) {
            scheduler.cancelAllForUser(1L)
        }

        verify(exactly = 0) {
            scheduler.cancelAllForUser(2L)
        }
    }

    @Test fun unreadableSessionDiscardReturnsToLoginWithoutAccountDeletion(): Unit = runBlocking {
        val error = StorageError.ReadError()
        val coordinator = createCoordinator()
        coEvery { restoreSessionUseCase() } returns Result.Error(error)
        coEvery { logoutUserUseCase() } returns Result.Success(Unit)
        coordinator.restoreSession()
        assertIs<Result.Success<Unit>>(coordinator.discardSavedSession(error))
        assertIs<AuthState.Unauthenticated>(coordinator.authState.value)
        coVerify(exactly = 1) { logoutUserUseCase() }
        coVerify(exactly = 0) { deleteUserUseCase(any(), any()) }
        verify(exactly = 0) { scheduler.cancelAllForUser(any()) }
    }

    @Test fun failedSessionDeletionPreservesTheFailedAuthState(): Unit = runBlocking {
        val error = StorageError.CorruptedData()
        val failure = StorageError.DeleteError()
        val coordinator = createCoordinator()
        coEvery { restoreSessionUseCase() } returns Result.Error(error)
        coEvery { logoutUserUseCase() } returns Result.Error(failure)
        coordinator.restoreSession()
        val before = coordinator.authState.value
        assertSame(failure, assertIs<Result.Error<*>>(coordinator.discardSavedSession(error)).error)
        assertSame(before, coordinator.authState.value)
    }

    @Test fun discardRejectsAnOldConfirmationAfterRetry(): Unit = runBlocking {
        val old = StorageError.ReadError()
        val newer = StorageError.ReadError()
        val coordinator = createCoordinator()
        coEvery { restoreSessionUseCase() } returnsMany listOf(Result.Error(old), Result.Error(newer))
        coordinator.restoreSession()
        coordinator.restoreSession()
        assertIs<Result.Error<*>>(coordinator.discardSavedSession(old))
        assertSame(newer, assertIs<AuthState.Error>(coordinator.authState.value).error)
        coVerify(exactly = 0) { logoutUserUseCase() }
    }

    @Test fun discardIsUnavailableForOtherFailuresOrHealthyAuthentication(): Unit = runBlocking {
        val unrelated = StorageError.WriteError()
        val coordinator = createCoordinator()
        coEvery { restoreSessionUseCase() } returns Result.Error(unrelated)
        coordinator.restoreSession()
        assertIs<Result.Error<*>>(coordinator.discardSavedSession(unrelated))
        authenticate(coordinator)
        assertIs<Result.Error<*>>(coordinator.discardSavedSession(StorageError.ReadError()))
        assertIs<AuthState.Authenticated>(coordinator.authState.value)
        coVerify(exactly = 0) { logoutUserUseCase() }
    }

    @Test fun cancelledDiscardPropagatesWithoutReportingSuccess(): Unit = runBlocking {
        val error = StorageError.ReadError()
        val coordinator = createCoordinator()
        coEvery { restoreSessionUseCase() } returns Result.Error(error)
        coEvery { logoutUserUseCase() } throws CancellationException("cancelled")
        coordinator.restoreSession()
        assertFailsWith<CancellationException> { coordinator.discardSavedSession(error) }
        assertIs<AuthState.Error>(coordinator.authState.value)
    }

    @Test fun retryWaitsForConfirmedDiscardToFinish(): Unit = runBlocking {
        val error = StorageError.ReadError()
        val gate = CompletableDeferred<Unit>()
        val coordinator = createCoordinator()
        coEvery { restoreSessionUseCase() } returnsMany listOf(
            Result.Error(error), Result.Success(AuthState.Unauthenticated(AuthState.Unauthenticated.Reason.NotLoggedIn)))
        coEvery { logoutUserUseCase() } coAnswers { gate.await(); Result.Success(Unit) }
        coordinator.restoreSession()
        val discard = async(start = CoroutineStart.UNDISPATCHED) { coordinator.discardSavedSession(error) }
        val retry = async { coordinator.restoreSession() }
        yield()
        coVerify(exactly = 1) { restoreSessionUseCase() }
        gate.complete(Unit)
        assertIs<Result.Success<Unit>>(discard.await())
        retry.await()
        assertIs<AuthState.Unauthenticated>(coordinator.authState.value)
        coVerify(exactly = 2) { restoreSessionUseCase() }
    }
}

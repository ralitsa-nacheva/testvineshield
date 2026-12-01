package com.rncoding.testvineshield.core.domain.backup

import com.rncoding.testvineshield.core.domain.auth.*
import com.rncoding.testvineshield.core.domain.datamodels.UserDomainModel
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import io.mockk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.*

class CaptureBackupSnapshotUseCaseTest {
    private val coordinator = mockk<AuthSessionCoordinator>()
    private val repository = mockk<BackupSnapshotRepository>()
    private val clock = mockk<AppClock>()
    private val initial = AuthState.Authenticated(UserDomainModel(1, "local@example.invalid"))
    private val auth = MutableStateFlow<AuthState>(initial)
    private val snapshot = OwnedBackupSnapshot(sourceRoomVersion = 12, sourceOwnerId = 1, capturedAtMillis = 100, tables = emptyList())
    private fun useCase(): CaptureBackupSnapshotUseCase {
        every { coordinator.authState } returns auth
        every { clock.nowMillis() } returns 100L
        return CaptureBackupSnapshotUseCase(coordinator, repository, clock)
    }
    @Test fun authenticatedOwnerAndTimeArePassedToRepository() = runTest {
        coEvery { repository.capture(1, 100) } returns Result.Success(snapshot)
        assertEquals(Result.Success(snapshot), useCase()())
    }
    @Test fun lockedOrLoggedOutCannotCapture() = runTest {
        val useCase = useCase()
        auth.value = AuthState.Locked(AuthState.Locked.LockReason.InactivityTimeout)
        assertEquals(Result.Error(AuthError.NoActiveSession), useCase())
        auth.value = AuthState.Unauthenticated(AuthState.Unauthenticated.Reason.LoggedOut)
        assertEquals(Result.Error(AuthError.NoActiveSession), useCase())
        coVerify(exactly = 0) { repository.capture(any(), any()) }
    }
    @Test fun replacementSameOwnerAuthenticationRejectsSnapshot() = runTest {
        coEvery { repository.capture(any(), any()) } coAnswers {
            // StateFlow suppresses equal states: simulate logout plus reauthentication.
            auth.value = AuthState.Unauthenticated(AuthState.Unauthenticated.Reason.LoggedOut)
            auth.value = AuthState.Authenticated(initial.user)
            Result.Success(snapshot)
        }
        assertEquals(Result.Error(AuthError.NoActiveSession), useCase()())
    }
    @Test fun forgedOwnerAndReadFailureDoNotReturnData() = runTest {
        val useCase = useCase()
        coEvery { repository.capture(any(), any()) } returns Result.Success(snapshot.copy(sourceOwnerId = 2))
        assertEquals(Result.Error(AuthError.Unauthorized), useCase())
        val failure = DatabaseError.Unknown(DatabaseError.Operation.READ)
        coEvery { repository.capture(any(), any()) } returns Result.Error(failure)
        assertEquals(Result.Error(failure), useCase())
    }
    @Test fun cancellationStillPropagates() = runTest {
        coEvery { repository.capture(any(), any()) } throws CancellationException("cancelled")
        assertFailsWith<CancellationException> { useCase()() }
    }
}

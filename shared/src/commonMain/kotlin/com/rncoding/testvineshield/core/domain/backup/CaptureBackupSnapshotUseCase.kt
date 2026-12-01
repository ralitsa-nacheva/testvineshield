package com.rncoding.testvineshield.core.domain.backup

import com.rncoding.testvineshield.core.domain.auth.AuthSessionCoordinator
import com.rncoding.testvineshield.core.domain.auth.AuthState
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.time.AppClock
import kotlinx.coroutines.CancellationException

/** Not wired to file saving: encryption and authenticated restore must precede user-facing backup. */
class CaptureBackupSnapshotUseCase(
    private val auth: AuthSessionCoordinator,
    private val repository: BackupSnapshotRepository,
    private val clock: AppClock
) {
    suspend operator fun invoke(): Result<OwnedBackupSnapshot, AppError> {
        val session = auth.authState.value as? AuthState.Authenticated
            ?: return Result.Error(AuthError.NoActiveSession)
        return try {
            val result = repository.capture(session.user.userId, clock.nowMillis())
            // Reject lock, logout, account updates and a replacement login even for the same owner.
            if (auth.authState.value !== session) return Result.Error(AuthError.NoActiveSession)
            if (result is Result.Success && result.data.sourceOwnerId != session.user.userId)
                return Result.Error(AuthError.Unauthorized)
            result
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { Result.Error(DatabaseError.Unknown(DatabaseError.Operation.READ, error)) }
    }
}

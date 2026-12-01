package com.rncoding.testvineshield.core.domain.backup

import com.rncoding.testvineshield.core.domain.auth.AuthSessionCoordinator
import com.rncoding.testvineshield.core.domain.auth.AuthState
import com.rncoding.testvineshield.core.domain.error.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Produces encrypted bytes only. File/UI adapters must recheck the session before actual saving. */
class PrepareEncryptedBackupUseCase(
    private val auth: AuthSessionCoordinator,
    private val capture: CaptureBackupSnapshotUseCase,
    private val codec: BackupArchiveCodec
) {
    suspend operator fun invoke(passphrase: CharArray): Result<PreparedBackupDocument, AppError> {
        val session = auth.authState.value as? AuthState.Authenticated
            ?: return Result.Error(AuthError.NoActiveSession)
        if (passphrase.size > 1024) return Result.Error(BackupError(BackupFailure.InvalidPassphrase))
        val secret = passphrase.copyOf()
        var encrypted: ByteArray? = null
        var delivered = false
        try {
            val snapshot = when (val result = capture()) {
                is Result.Error -> return Result.Error(result.error)
                is Result.Success -> result.data
            }
            if (auth.authState.value !== session || snapshot.sourceOwnerId != session.user.userId)
                return Result.Error(AuthError.NoActiveSession)
            val bytes = codec.seal(snapshot, secret).also { encrypted = it }
            currentCoroutineContext().ensureActive()
            if (auth.authState.value !== session) return Result.Error(AuthError.NoActiveSession)
            val document = PreparedBackupDocument(
                fileName = "vineshield-backup-${snapshot.capturedAtMillis}.vshieldbackup",
                mimeType = "application/octet-stream", content = bytes,
                recordCount = snapshot.tables.sumOf { it.rows.size }
            )
            delivered = true
            return Result.Success(document)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: BackupCipherException) {
            val reason = when (failure.reason) {
                BackupCipherFailure.InvalidPassphrase -> BackupFailure.InvalidPassphrase
                BackupCipherFailure.TooLarge -> BackupFailure.TooLarge
                BackupCipherFailure.CannotOpen -> BackupFailure.CannotOpen
                BackupCipherFailure.InvalidFormat -> BackupFailure.InvalidData
                BackupCipherFailure.ProviderUnavailable -> BackupFailure.Unavailable
            }
            return Result.Error(BackupError(reason))
        } catch (failure: BackupPayloadException) {
            return Result.Error(BackupError(if (failure.reason == BackupPayloadFailure.TooLarge)
                BackupFailure.TooLarge else BackupFailure.InvalidData))
        } catch (_: Exception) { return Result.Error(UnexpectedError()) }
        finally { secret.fill('\u0000'); if (!delivered) encrypted?.fill(0) }
    }
}

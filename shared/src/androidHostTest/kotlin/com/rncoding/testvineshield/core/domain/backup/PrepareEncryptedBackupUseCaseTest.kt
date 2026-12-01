package com.rncoding.testvineshield.core.domain.backup

import com.rncoding.testvineshield.core.data.backup.BackupPayloadFixture
import com.rncoding.testvineshield.core.domain.auth.*
import com.rncoding.testvineshield.core.domain.datamodels.UserDomainModel
import com.rncoding.testvineshield.core.domain.error.*
import io.mockk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.*

class PrepareEncryptedBackupUseCaseTest {
    private val coordinator = mockk<AuthSessionCoordinator>()
    private val capture = mockk<CaptureBackupSnapshotUseCase>()
    private val codec = mockk<BackupArchiveCodec>()
    private val auth = MutableStateFlow<AuthState>(AuthState.Authenticated(UserDomainModel(1, "local@example.invalid")))
    private fun useCase(): PrepareEncryptedBackupUseCase {
        every { coordinator.authState } returns auth
        coEvery { capture() } returns Result.Success(BackupPayloadFixture.snapshot())
        return PrepareEncryptedBackupUseCase(coordinator, capture, codec)
    }
    @Test fun returnsOnlyEncryptedDocumentAndPreservesCallerPassphrase() = runTest {
        val useCase = useCase(); val encrypted = byteArrayOf(4, 5)
        coEvery { codec.seal(any(), any()) } returns encrypted
        val password = "separate passphrase".toCharArray()
        val document = assertIs<Result.Success<PreparedBackupDocument>>(useCase(password)).data
        assertSame(encrypted, document.content)
        assertEquals("vineshield-backup-123.vshieldbackup", document.fileName)
        assertEquals("application/octet-stream", document.mimeType)
        assertEquals("separate passphrase", password.concatToString())
    }
    @Test fun sessionChangeDuringEncryptionDiscardsPreparedBytes() = runTest {
        val useCase = useCase(); val encrypted = byteArrayOf(4, 5)
        coEvery { codec.seal(any(), any()) } coAnswers {
            auth.value = AuthState.Locked(AuthState.Locked.LockReason.InactivityTimeout)
            encrypted
        }
        assertEquals(Result.Error(AuthError.NoActiveSession), useCase("separate passphrase".toCharArray()))
        assertContentEquals(byteArrayOf(0, 0), encrypted)
    }
    @Test fun cipherAndPayloadFailuresRemainTyped() = runTest {
        val useCase = useCase()
        coEvery { codec.seal(any(), any()) } throws BackupCipherException(BackupCipherFailure.ProviderUnavailable)
        assertEquals(Result.Error(BackupError(BackupFailure.Unavailable)), useCase("separate passphrase".toCharArray()))
        coEvery { codec.seal(any(), any()) } throws BackupPayloadException(BackupPayloadFailure.TooLarge)
        assertEquals(Result.Error(BackupError(BackupFailure.TooLarge)), useCase("separate passphrase".toCharArray()))
    }
    @Test fun cancellationPropagatesAndClearsOwnedSecretCopy() = runTest {
        val useCase = useCase(); var secret: CharArray? = null
        coEvery { codec.seal(any(), any()) } coAnswers {
            secret = secondArg<CharArray>(); throw CancellationException()
        }
        assertFailsWith<CancellationException> { useCase("separate passphrase".toCharArray()) }
        assertTrue(assertNotNull(secret).all { it == '\u0000' })
    }
}

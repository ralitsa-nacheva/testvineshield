package com.rncoding.testvineshield.core.presentation.backup

import androidx.lifecycle.ViewModelStore
import com.rncoding.testvineshield.core.data.backup.crypto.BackupEnvelopeVectors
import com.rncoding.testvineshield.core.domain.auth.*
import com.rncoding.testvineshield.core.domain.backup.*
import com.rncoding.testvineshield.core.domain.datamodels.UserDomainModel
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.security.SessionManager
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class BackupViewModelTest {
    private val coordinator = mockk<AuthSessionCoordinator>()
    private val sessions = mockk<SessionManager>()
    private val prepare = mockk<PrepareEncryptedBackupUseCase>()
    private val saver = mockk<BackupDocumentSaver>()
    private val auth = MutableStateFlow<AuthState>(AuthState.Authenticated(UserDomainModel(1, "local@example.invalid")))
    private lateinit var dispatcher: TestDispatcher
    private lateinit var store: ViewModelStore
    private lateinit var document: PreparedBackupDocument
    @Before fun before() {
        dispatcher = StandardTestDispatcher(); Dispatchers.setMain(dispatcher); store = ViewModelStore()
        document = PreparedBackupDocument("vineshield-backup-123.vshieldbackup", "application/octet-stream",
            BackupEnvelopeVectors.hex(BackupEnvelopeVectors.values.first().envelopeHex), 1)
        every { coordinator.authState } returns auth
        coEvery { coordinator.checkSession() } returns Unit
        coEvery { sessions.getSessionState() } returns Result.Success(SessionState.Active)
        coEvery { prepare(any()) } returns Result.Success(document)
        coEvery { saver.save(any(), any()) } returns BackupSaveResult.Saved
    }
    @After fun after() {
        try { store.clear(); dispatcher.scheduler.advanceUntilIdle() }
        finally { Dispatchers.resetMain() }
    }
    private fun vm() = BackupViewModel(1, coordinator, sessions, prepare).also { store.put("backup", it) }
    private fun fill(vm: BackupViewModel) {
        vm.onPassphrase("separate backup passphrase"); vm.onConfirmation("separate backup passphrase"); vm.onAcknowledged(true)
    }
    @Test fun duplicateTapIsRejectedAndSuccessClearsSecretsAndDocumentBytes() = runTest {
        val gate = CompletableDeferred<Unit>(); var secret: CharArray? = null
        coEvery { prepare(any()) } coAnswers { secret = firstArg<CharArray>(); gate.await(); Result.Success(document) }
        val vm = vm(); runCurrent(); fill(vm)
        vm.save(saver); vm.save(saver)
        assertTrue(vm.state.value.busy); assertEquals("", vm.state.value.passphrase)
        gate.complete(Unit); advanceUntilIdle()
        coVerify(exactly = 1) { prepare(any()) }
        assertEquals(BackupNotice.Saved, vm.state.value.notice)
        assertTrue(assertNotNull(secret).all { it == '\u0000' })
        assertTrue(document.content.all { it == 0.toByte() })
        assertFalse(vm.state.value.busy)
    }
    @Test fun invalidPassphraseMismatchAndMissingAcknowledgementDoNotPrepare() = runTest {
        val vm = vm(); runCurrent()
        vm.onPassphrase("short"); vm.onConfirmation("different"); vm.save(saver)
        assertTrue(vm.state.value.passphraseError); assertTrue(vm.state.value.confirmationError)
        assertTrue(vm.state.value.acknowledgementError)
        coVerify(exactly = 0) { prepare(any()) }
    }
    @Test fun expiredSessionWhilePickerIsOpenCannotWriteOrReportSaved() = runTest {
        coEvery { saver.save(any(), any()) } coAnswers {
            coEvery { sessions.getSessionState() } returns Result.Success(SessionState.TimedOut)
            val permission = secondArg<suspend () -> Boolean>()
            assertFalse(permission())
            BackupSaveResult.Interrupted
        }
        val vm = vm(); runCurrent(); fill(vm); vm.save(saver); advanceUntilIdle()
        assertEquals(BackupNotice.Interrupted, vm.state.value.notice)
        coVerify(exactly = 1) { coordinator.checkSession() }
    }
    @Test fun changedAuthenticationCancelsPendingPreparationAndClearsSecret() = runTest {
        val gate = CompletableDeferred<Unit>(); var secret: CharArray? = null
        coEvery { prepare(any()) } coAnswers { secret = firstArg<CharArray>(); gate.await(); Result.Success(document) }
        val vm = vm(); runCurrent(); fill(vm); vm.save(saver)
        auth.value = AuthState.Locked(AuthState.Locked.LockReason.InactivityTimeout); advanceUntilIdle()
        assertFalse(vm.state.value.busy); assertEquals(BackupNotice.Interrupted, vm.state.value.notice)
        assertTrue(assertNotNull(secret).all { it == '\u0000' })
        coVerify(exactly = 0) { saver.save(any(), any()) }
    }
    @Test fun backgroundClearsDraftsButDoesNotCancelAuthorizedPicker() = runTest {
        val gate = CompletableDeferred<Unit>()
        coEvery { saver.save(any(), any()) } coAnswers { gate.await(); BackupSaveResult.Saved }
        val vm = vm(); runCurrent(); fill(vm); vm.clearSecrets()
        assertEquals("", vm.state.value.passphrase); assertFalse(vm.state.value.acknowledged)
        fill(vm); vm.save(saver); runCurrent(); vm.clearSecrets()
        assertTrue(vm.state.value.busy)
        gate.complete(Unit); advanceUntilIdle(); assertEquals(BackupNotice.Saved, vm.state.value.notice)
    }
    @Test fun nativeFailureIsVisibleAndDoesNotRetainPassphrase() = runTest {
        coEvery { saver.save(any(), any()) } returns BackupSaveResult.Failed
        val vm = vm(); runCurrent(); fill(vm); vm.save(saver); advanceUntilIdle()
        assertTrue(vm.state.value.saveFailed); assertEquals("", vm.state.value.passphrase)
        assertNull(vm.state.value.notice)
    }
    @Test fun immediateCancellationReleasesBusyGuardAndClearsOwnedSecret() = runTest {
        val gate = CompletableDeferred<Unit>(); var secret: CharArray? = null
        coEvery { prepare(any()) } coAnswers { secret = firstArg<CharArray>(); gate.await(); Result.Success(document) }
        val vm = vm(); runCurrent(); fill(vm); vm.save(saver); vm.cancel(); advanceUntilIdle()
        assertFalse(vm.state.value.busy); assertEquals(BackupNotice.Interrupted, vm.state.value.notice)
        assertTrue(assertNotNull(secret).all { it == '\u0000' })
    }
    @Test fun preparationFailureNeverOpensFilePicker() = runTest {
        val error = BackupError(BackupFailure.TooLarge)
        coEvery { prepare(any()) } returns Result.Error(error)
        val vm = vm(); runCurrent(); fill(vm); vm.save(saver); advanceUntilIdle()
        assertSame(error, vm.state.value.error)
        coVerify(exactly = 0) { saver.save(any(), any()) }
    }
    @Test fun pickerCancellationIsNotSavedOrWriteFailure() = runTest {
        coEvery { saver.save(any(), any()) } returns BackupSaveResult.Cancelled
        val vm = vm(); runCurrent(); fill(vm); vm.save(saver); advanceUntilIdle()
        assertEquals(BackupNotice.Cancelled, vm.state.value.notice); assertFalse(vm.state.value.saveFailed)
    }
}

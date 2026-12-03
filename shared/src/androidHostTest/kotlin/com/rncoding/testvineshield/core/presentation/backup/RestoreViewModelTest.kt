package com.rncoding.testvineshield.core.presentation.backup

import androidx.lifecycle.ViewModelStore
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
class RestoreViewModelTest {
    private val auth=mockk<AuthSessionCoordinator>()
    private val sessions=mockk<SessionManager>()
    private val engine=mockk<BackupRestoreEngine>()
    private val reader=mockk<BackupDocumentReader>()
    private val authState=MutableStateFlow<AuthState>(AuthState.Authenticated(UserDomainModel(1,"owner@example.invalid")))
    private lateinit var dispatcher: TestDispatcher
    private lateinit var store: ViewModelStore
    private lateinit var bytes: ByteArray
    private var ticket: StagedBackupImport=preview()
    private fun preview(legacy: Boolean=false)=object: StagedBackupImport() {
        override val preview=BackupImportPreview(if(legacy) 1 else 3,100,2,20,1,1,legacy)
    }
    @Before fun setup() {
        dispatcher=StandardTestDispatcher();Dispatchers.setMain(dispatcher);store=ViewModelStore()
        bytes=ByteArray(129) {it.toByte()}.also {"VSHLDBK1".encodeToByteArray().copyInto(it)}
        every {auth.authState} returns authState
        coEvery {auth.checkSession()} returns Unit
        coEvery {sessions.getSessionState()} returns Result.Success(SessionState.Active)
        coEvery {reader.read(any())} returns BackupReadResult.Selected(bytes)
        coEvery {engine.stage(any(),any())} coAnswers {Result.Success(ticket)}
        coEvery {engine.commit(any(),any())} returns Result.Success(BackupImportOutcome(2,17))
    }
    @After fun close() {try {store.clear();dispatcher.scheduler.advanceUntilIdle()} finally {Dispatchers.resetMain()}}
    private fun vm()=RestoreViewModel(1,auth,sessions,engine).also {store.put("restore",it)}
    private suspend fun select(vm: RestoreViewModel) {vm.select(reader);dispatcher.scheduler.advanceUntilIdle()}
    private suspend fun stage(vm: RestoreViewModel) {select(vm);vm.onPassphrase("exact backup passphrase");vm.validateArchive();dispatcher.scheduler.advanceUntilIdle()}

    @Test fun selectionAndPreviewNeverCommitAndClearConsumedBytesAndSecret() = runTest {
        val vm=vm();runCurrent();var secret: CharArray?=null
        coEvery {engine.stage(any(),any())} coAnswers {secret=secondArg<CharArray>();Result.Success(ticket)}
        stage(vm)
        assertNotNull(vm.state.value.preview);assertEquals("",vm.state.value.passphrase)
        assertTrue(bytes.all {it==0.toByte()});assertTrue(assertNotNull(secret).all {it=='\u0000'})
        coVerify(exactly=0) {engine.commit(any(),any())}
    }
    @Test fun appendAndLegacyAcknowledgementsAreRequiredBeforeCommit() = runTest {
        ticket=preview(true);val vm=vm();runCurrent();stage(vm)
        vm.confirmRestore();assertTrue(vm.state.value.acknowledgementError)
        vm.onAppendAcknowledged(true);vm.confirmRestore();assertTrue(vm.state.value.acknowledgementError)
        coVerify(exactly=0) {engine.commit(any(),any())}
        vm.onLegacyAcknowledged(true);vm.confirmRestore();advanceUntilIdle()
        coVerify(exactly=1) {engine.commit(ticket,true)}
        assertEquals(RestoreNotice.Restored,vm.state.value.notice)
    }
    @Test fun doubleConfirmIsOneCommitAndDisplaysActualInsertedCount() = runTest {
        val vm=vm();runCurrent();stage(vm);vm.onAppendAcknowledged(true)
        val gate=CompletableDeferred<Unit>()
        coEvery {engine.commit(any(),any())} coAnswers {gate.await();Result.Success(BackupImportOutcome(2,17))}
        vm.confirmRestore();vm.confirmRestore();assertTrue(vm.state.value.busy)
        gate.complete(Unit);advanceUntilIdle()
        coVerify(exactly=1) {engine.commit(any(),false)}
        assertEquals(17,vm.state.value.outcome?.insertedRecordCount);assertNull(vm.state.value.preview)
    }
    @Test fun wrongPassphraseRetainsOnlyEncryptedFileForExplicitRetry() = runTest {
        val vm=vm();runCurrent();select(vm);vm.onPassphrase("wrong passphrase")
        coEvery {engine.stage(any(),any())} returns Result.Error(BackupError(BackupFailure.CannotOpen))
        vm.validateArchive();advanceUntilIdle()
        assertTrue(vm.state.value.fileSelected);assertEquals("",vm.state.value.passphrase);assertFalse(bytes.all {it==0.toByte()})
        assertEquals(BackupError(BackupFailure.CannotOpen),vm.state.value.error)
        vm.cancel();assertTrue(bytes.all {it==0.toByte()});coVerify(exactly=0) {engine.commit(any(),any())}
    }
    @Test fun invalidPassphraseDoesNotOpenArchive() = runTest {
        val vm=vm();runCurrent();select(vm);vm.onPassphrase("   ");vm.validateArchive();advanceUntilIdle()
        assertTrue(vm.state.value.passphraseError);coVerify(exactly=0) {engine.stage(any(),any())}
    }
    @Test fun expiredPreviewNeverRetriesAutomatically() = runTest {
        val vm=vm();runCurrent();stage(vm);vm.onAppendAcknowledged(true)
        coEvery {engine.commit(any(),any())} returns Result.Error(BackupImportError(BackupImportFailure.Expired))
        vm.confirmRestore();advanceUntilIdle();vm.confirmRestore();advanceUntilIdle()
        assertEquals(BackupImportError(BackupImportFailure.Expired),vm.state.value.error)
        coVerify(exactly=1) {engine.commit(any(),any())}
    }
    @Test fun cancellationDuringCommitIsUncertainAndCannotRecommitTicket() = runTest {
        val vm=vm();runCurrent();stage(vm);vm.onAppendAcknowledged(true)
        val gate=CompletableDeferred<Unit>()
        coEvery {engine.commit(any(),any())} coAnswers {gate.await();Result.Success(BackupImportOutcome(2,17))}
        vm.confirmRestore();vm.cancel();advanceUntilIdle()
        assertEquals(RestoreNotice.OutcomeUnknown,vm.state.value.notice);assertNull(vm.state.value.preview)
        vm.confirmRestore();coVerify(exactly=1) {engine.commit(any(),any())}
    }
    @Test fun accountChangeClearsPreviewDraftAndResult() = runTest {
        val vm=vm();runCurrent();stage(vm)
        authState.value=AuthState.Authenticated(UserDomainModel(2,"other@example.invalid"));advanceUntilIdle()
        assertNull(vm.state.value.preview);assertEquals("",vm.state.value.passphrase);assertNull(vm.state.value.outcome)
        vm.confirmRestore();coVerify(exactly=0) {engine.commit(any(),any())}
    }
    @Test fun timedOutSessionAtConfirmationDoesNotInvokeWriter() = runTest {
        val vm=vm();runCurrent();stage(vm);vm.onAppendAcknowledged(true)
        coEvery {sessions.getSessionState()} returns Result.Success(SessionState.TimedOut)
        vm.confirmRestore();advanceUntilIdle()
        assertEquals(AuthError.NoActiveSession,vm.state.value.error);coVerify(exactly=0) {engine.commit(any(),any())}
    }
    @Test fun backgroundDiscardsIdleFileAndPreviewButAllowsSystemPicker() = runTest {
        val vm=vm();runCurrent();select(vm);vm.onPassphrase("secret");vm.onBackground()
        assertFalse(vm.state.value.fileSelected);assertEquals("",vm.state.value.passphrase);assertTrue(bytes.all {it==0.toByte()})
        bytes=ByteArray(129) {1};coEvery {reader.read(any())} returns BackupReadResult.Selected(bytes)
        val gate=CompletableDeferred<Unit>()
        coEvery {reader.read(any())} coAnswers {gate.await();BackupReadResult.Selected(bytes)}
        vm.select(reader);vm.onBackground();assertTrue(vm.state.value.busy)
        gate.complete(Unit);advanceUntilIdle();assertTrue(vm.state.value.fileSelected)
    }
    @Test fun lockWhileValidatingCancelsAndWipesOwnedBuffers() = runTest {
        val vm=vm();runCurrent();select(vm);vm.onPassphrase("exact backup passphrase")
        var secret: CharArray?=null
        coEvery {engine.stage(any(),any())} coAnswers {secret=secondArg<CharArray>();awaitCancellation()}
        vm.validateArchive();authState.value=AuthState.Locked(AuthState.Locked.LockReason.InactivityTimeout);advanceUntilIdle()
        assertNull(vm.state.value.preview);assertTrue(bytes.all {it==0.toByte()});assertTrue(assertNotNull(secret).all {it=='\u0000'})
    }
    @Test fun fileCancellationAndReadFailuresDoNotReachEngine() = runTest {
        val vm=vm();runCurrent()
        for(result in listOf(BackupReadResult.Cancelled,BackupReadResult.Failed,BackupReadResult.TooLarge,BackupReadResult.InvalidData)) {
            coEvery {reader.read(any())} returns result
            vm.select(reader);advanceUntilIdle();assertFalse(vm.state.value.fileSelected)
        }
        coVerify(exactly=0) {engine.stage(any(),any())};coVerify(exactly=0) {engine.commit(any(),any())}
    }
    @Test fun previewIsLostWhenViewModelIsRecreatedAndBytesAreNotSaved() = runTest {
        val vm=vm();runCurrent();stage(vm);store.clear();advanceUntilIdle()
        val recreated=RestoreViewModel(1,auth,sessions,engine);store.put("new",recreated);runCurrent()
        assertNull(recreated.state.value.preview);assertFalse(recreated.state.value.fileSelected);assertEquals("",recreated.state.value.passphrase)
    }
    @Test fun lateReadResultForAnotherAccountIsDiscardedAndWiped() = runTest {
        val vm=vm();runCurrent()
        coEvery {reader.read(any())} coAnswers {
            authState.value=AuthState.Authenticated(UserDomainModel(2,"other@example.invalid"))
            BackupReadResult.Selected(bytes)
        }
        vm.select(reader);advanceUntilIdle()
        assertFalse(vm.state.value.fileSelected);assertTrue(bytes.all {it==0.toByte()})
        coVerify(exactly=0) {engine.stage(any(),any())}
    }
    @Test fun backgroundPreviewCannotBeConfirmedOnReturn() = runTest {
        val vm=vm();runCurrent();stage(vm);vm.onAppendAcknowledged(true);vm.onBackground()
        assertNull(vm.state.value.preview);vm.confirmRestore();advanceUntilIdle()
        coVerify(exactly=0) {engine.commit(any(),any())}
    }
    @Test fun unexpectedCommitFailureIsNotClaimedAsRollback() = runTest {
        val vm=vm();runCurrent();stage(vm);vm.onAppendAcknowledged(true)
        coEvery {engine.commit(any(),any())} throws IllegalStateException("unknown completion")
        vm.confirmRestore();advanceUntilIdle()
        assertEquals(RestoreNotice.OutcomeUnknown,vm.state.value.notice)
        assertNull(vm.state.value.outcome);assertNull(vm.state.value.preview)
    }
    @Test fun catalogueConflictOffersNoCommitOrImplicitMerge() = runTest {
        val vm=vm();runCurrent()
        coEvery {engine.stage(any(),any())} returns Result.Error(BackupImportError(BackupImportFailure.Conflict))
        stage(vm)
        assertEquals(BackupImportError(BackupImportFailure.Conflict),vm.state.value.error)
        assertNull(vm.state.value.preview);assertTrue(vm.state.value.fileSelected)
        vm.onAppendAcknowledged(true);vm.confirmRestore();advanceUntilIdle()
        coVerify(exactly=0) {engine.commit(any(),any())}
    }
}

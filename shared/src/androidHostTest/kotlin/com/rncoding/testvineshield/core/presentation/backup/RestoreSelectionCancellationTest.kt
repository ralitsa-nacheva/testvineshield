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
class RestoreSelectionCancellationTest {
    private val auth=mockk<AuthSessionCoordinator>()
    private val sessions=mockk<SessionManager>()
    private val authState=MutableStateFlow<AuthState>(AuthState.Authenticated(UserDomainModel(1,"owner@example.invalid")))
    private lateinit var dispatcher:TestDispatcher
    private lateinit var store:ViewModelStore
    private var engineCalls=0
    private val engine=object:BackupRestoreEngine {
        override suspend fun stage(envelope:ByteArray,passphrase:CharArray):Result<StagedBackupImport,AppError> {
            engineCalls++;error("Selection must not validate an archive")
        }
        override suspend fun commit(staged:StagedBackupImport,acknowledgeLegacyCatalogue:Boolean):Result<BackupImportOutcome,AppError> {
            engineCalls++;error("Selection must not import records")
        }
    }
    @Before fun setup() {
        dispatcher=StandardTestDispatcher();Dispatchers.setMain(dispatcher);store=ViewModelStore()
        every {auth.authState} returns authState
        coEvery {auth.checkSession()} returns Unit
        coEvery {sessions.getSessionState()} returns Result.Success(SessionState.Active)
    }
    @After fun close() {try {store.clear();dispatcher.scheduler.advanceUntilIdle()} finally {Dispatchers.resetMain()}}
    private fun vm()=RestoreViewModel(1,auth,sessions,engine).also {store.put("restore",it)}
    private fun bytes()=ByteArray(129) {1}.also {"VSHLDBK1".encodeToByteArray().copyInto(it)}
    private fun reader(block:suspend (() -> Boolean,() -> Unit)->BackupReadResult)=object:ProgressBackupDocumentReader {
        override suspend fun readWithProgress(mayRead:()->Boolean,onReading:()->Unit)=block(mayRead,onReading)
    }
    @Test fun pickerBackgroundIsAllowedAndChosenFileEntersReading() = runTest {
        val vm=vm();runCurrent();val choose=CompletableDeferred<Unit>();val read=CompletableDeferred<Unit>();val bytes=bytes()
        vm.select(reader { permission,onReading ->
            choose.await();assertTrue(permission());onReading();read.await();BackupReadResult.Selected(bytes)
        });runCurrent()
        assertEquals(RestorePhase.Selecting,vm.state.value.phase)
        vm.onBackground();assertTrue(vm.state.value.busy);assertFalse(vm.state.value.cancelling)
        choose.complete(Unit);runCurrent();assertEquals(RestorePhase.Reading,vm.state.value.phase)
        read.complete(Unit);advanceUntilIdle()
        assertTrue(vm.state.value.fileSelected);assertFalse(vm.state.value.busy);assertNull(vm.state.value.phase)
        vm.cancel();assertTrue(bytes.all {it==0.toByte()});assertEquals(0,engineCalls)
    }
    @Test fun pickerCancelReturnsIdleAndNextSelectedFileCanBeCleared() = runTest {
        val vm=vm();runCurrent();val bytes=bytes();var reads=0
        val adapter=reader { _,onReading ->
            if(++reads==1) BackupReadResult.Cancelled else {onReading();BackupReadResult.Selected(bytes)}
        }
        vm.select(adapter);advanceUntilIdle()
        assertEquals(RestoreNotice.Cancelled,vm.state.value.notice);assertFalse(vm.state.value.busy)
        assertFalse(vm.state.value.fileSelected)
        vm.select(adapter);advanceUntilIdle();assertTrue(vm.state.value.fileSelected)
        vm.onPassphrase("a private draft");vm.cancel()
        assertFalse(vm.state.value.fileSelected);assertEquals("",vm.state.value.passphrase)
        assertTrue(bytes.all {it==0.toByte()});assertEquals(2,reads);assertEquals(0,engineCalls)
    }
    @Test fun readingCancelRejectsLateBytesAndBlocksOverlappingSelection() = runTest {
        val vm=vm();runCurrent();val finish=CompletableDeferred<Unit>();val bytes=bytes();var reads=0
        val adapter=reader { _,onReading ->
            reads++;onReading()
            withContext(NonCancellable) {finish.await();onReading();BackupReadResult.Selected(bytes)}
        }
        vm.select(adapter);runCurrent();assertEquals(RestorePhase.Reading,vm.state.value.phase)
        vm.cancel();assertTrue(vm.state.value.cancelling)
        vm.select(adapter);assertEquals(1,reads)
        finish.complete(Unit);advanceUntilIdle()
        assertFalse(vm.state.value.fileSelected);assertFalse(vm.state.value.busy);assertFalse(vm.state.value.cancelling)
        assertNull(vm.state.value.phase);assertTrue(bytes.all {it==0.toByte()})
        vm.select(reader { _,_-> BackupReadResult.Cancelled });advanceUntilIdle()
        assertEquals(RestoreNotice.Cancelled,vm.state.value.notice);assertEquals(0,engineCalls)
    }
    @Test fun backgroundDuringReadingCancelsUnlikeExternalPicker() = runTest {
        val vm=vm();runCurrent();var cancelled=false
        vm.select(reader { _,onReading ->
            onReading()
            try {awaitCancellation()} finally {cancelled=true}
        });runCurrent();assertEquals(RestorePhase.Reading,vm.state.value.phase)
        vm.onBackground();advanceUntilIdle()
        assertTrue(cancelled);assertFalse(vm.state.value.fileSelected);assertFalse(vm.state.value.busy)
        assertNull(vm.state.value.phase);assertEquals(0,engineCalls)
    }
}

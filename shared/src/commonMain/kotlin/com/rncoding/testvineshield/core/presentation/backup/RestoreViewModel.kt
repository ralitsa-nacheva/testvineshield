package com.rncoding.testvineshield.core.presentation.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rncoding.testvineshield.core.domain.auth.*
import com.rncoding.testvineshield.core.domain.backup.*
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.security.SessionManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal enum class RestorePhase { Selecting, Reading, Validating, Importing }
internal enum class RestoreNotice { Cancelled, Interrupted, OutcomeUnknown, Restored }
internal data class RestoreUiState(
    val fileSelected: Boolean=false, val fileBytes: Int=0, val passphrase: String="",
    val passphraseError: Boolean=false, val appendAcknowledged: Boolean=false,
    val legacyAcknowledged: Boolean=false, val acknowledgementError: Boolean=false,
    val preview: BackupImportPreview?=null, val busy: Boolean=false, val cancelling: Boolean=false,
    val phase: RestorePhase?=null, val notice: RestoreNotice?=null, val error: AppError?=null,
    val outcome: BackupImportOutcome?=null, val readFailed: Boolean=false
)

/** No URI, bytes, passphrase or ticket in SavedStateHandle/navigation/process restoration. */
internal class RestoreViewModel(
    private val ownerId: Long,
    private val auth: AuthSessionCoordinator,
    private val sessions: SessionManager,
    private val engine: BackupRestoreEngine
): ViewModel() {
    private val _state=MutableStateFlow(RestoreUiState())
    val state=_state.asStateFlow()
    private var envelope: ByteArray?=null
    private var staged: StagedBackupImport?=null
    private var boundSession: AuthState.Authenticated?=null
    private var job: Job?=null
    private var generation=0L

    init {viewModelScope.launch {
        auth.authState.collect { current ->
            if(current !is AuthState.Authenticated || current.user.userId!=ownerId ||
                (boundSession!=null && current!==boundSession)) {
                generation++;discardPrivate();boundSession=null
                val running=job?.isCompleted==false
                _state.value=RestoreUiState(busy=running,cancelling=running)
                job?.cancel()
            }
        }
    }}
    private fun discardPrivate() {envelope?.fill(0);envelope=null;staged=null}
    private fun currentSession(): AuthState.Authenticated? {
        val current=auth.authState.value as? AuthState.Authenticated ?: return null
        return current.takeIf {it.user.userId==ownerId && (boundSession==null || it===boundSession)}
    }
    private fun ready()=!_state.value.busy && job?.isCompleted!=false
    private fun stillCurrent(token: Long, session: AuthState.Authenticated)=
        token==generation && auth.authState.value===session && session.user.userId==ownerId
    private suspend fun allowed(session: AuthState.Authenticated): Boolean {
        if(auth.authState.value!==session || session.user.userId!=ownerId) return false
        val result=sessions.getSessionState()
        if(result !is Result.Success || result.data!=SessionState.Active) {auth.checkSession();return false}
        return auth.authState.value===session
    }
    private fun finished(token: Long) {
        if(token==generation) _state.value=_state.value.copy(busy=false,cancelling=false,phase=null)
        else _state.value=RestoreUiState()
    }
    fun onPassphrase(value: String) {if(ready() && _state.value.fileSelected)
        _state.value=_state.value.copy(passphrase=value.take(1025),passphraseError=false,notice=null,error=null)}
    fun onAppendAcknowledged(value: Boolean) {if(ready() && staged!=null)
        _state.value=_state.value.copy(appendAcknowledged=value,acknowledgementError=false)}
    fun onLegacyAcknowledged(value: Boolean) {if(ready() && staged!=null)
        _state.value=_state.value.copy(legacyAcknowledged=value,acknowledgementError=false)}

    fun select(reader: BackupDocumentReader) {
        if(!ready()) return
        val session=currentSession() ?: run {_state.value=RestoreUiState(error=AuthError.NoActiveSession);return}
        discardPrivate();boundSession=session
        val token=++generation
        _state.value=RestoreUiState(busy=true,phase=RestorePhase.Selecting)
        job=viewModelScope.launch(start=CoroutineStart.UNDISPATCHED) {
            var owned: ByteArray?=null
            try {
                if(!allowed(session)) {if(stillCurrent(token,session)) _state.value=_state.value.copy(error=AuthError.NoActiveSession);return@launch}
                val mayRead = { auth.authState.value===session && !_state.value.cancelling }
                val result = if(reader is ProgressBackupDocumentReader) reader.readWithProgress(mayRead) {
                    if(stillCurrent(token,session) && !_state.value.cancelling)
                        _state.value=_state.value.copy(phase=RestorePhase.Reading)
                } else reader.read(mayRead)
                if(result is BackupReadResult.Selected) owned=result.bytes
                currentCoroutineContext().ensureActive()
                if(!stillCurrent(token,session)) return@launch
                if(!allowed(session)) {if(stillCurrent(token,session)) _state.value=_state.value.copy(error=AuthError.NoActiveSession);return@launch}
                when(result) {
                    is BackupReadResult.Selected -> {
                        // Adapters are bounded; keep a defensive gate at the UI boundary too.
                        if(result.bytes.size !in 113..MAX_BACKUP_DOCUMENT_BYTES) {
                            _state.value=_state.value.copy(error=BackupError(if(result.bytes.size>MAX_BACKUP_DOCUMENT_BYTES) BackupFailure.TooLarge else BackupFailure.InvalidData))
                        } else {envelope=result.bytes;owned=null;_state.value=_state.value.copy(fileSelected=true,fileBytes=result.bytes.size)}
                    }
                    BackupReadResult.Cancelled -> _state.value=_state.value.copy(notice=RestoreNotice.Cancelled)
                    BackupReadResult.Interrupted -> _state.value=_state.value.copy(notice=RestoreNotice.Interrupted)
                    BackupReadResult.TooLarge -> _state.value=_state.value.copy(error=BackupError(BackupFailure.TooLarge))
                    BackupReadResult.InvalidData -> _state.value=_state.value.copy(error=BackupError(BackupFailure.InvalidData))
                    BackupReadResult.Failed -> _state.value=_state.value.copy(readFailed=true)
                }
            } catch(cancelled: CancellationException) {
                if(stillCurrent(token,session)) _state.value=_state.value.copy(notice=RestoreNotice.Cancelled)
                throw cancelled
            } catch(_: Exception) {if(stillCurrent(token,session)) _state.value=_state.value.copy(readFailed=true)}
            finally {owned?.fill(0);finished(token)}
        }
    }

    fun validateArchive() {
        if(!ready() || envelope==null) return
        val session=currentSession() ?: run {cancel();return}
        val secret=_state.value.passphrase.toCharArray()
        val valid=BackupPassphrasePolicy.isValid(secret,creating=false)
        if(!valid) {secret.fill('\u0000');_state.value=_state.value.copy(passphraseError=true);return}
        val bytes=envelope ?: run {secret.fill('\u0000');return}
        envelope=null;staged=null
        val token=++generation
        _state.value=RestoreUiState(busy=true,phase=RestorePhase.Validating)
        job=viewModelScope.launch(start=CoroutineStart.UNDISPATCHED) {
            var retainFile=false
            try {
                if(!allowed(session)) {if(stillCurrent(token,session)) _state.value=_state.value.copy(error=AuthError.NoActiveSession);return@launch}
                val result=engine.stage(bytes,secret)
                currentCoroutineContext().ensureActive()
                if(!stillCurrent(token,session)) return@launch
                if(!allowed(session)) {if(stillCurrent(token,session)) _state.value=_state.value.copy(error=AuthError.NoActiveSession);return@launch}
                when(result) {
                    is Result.Success -> {staged=result.data;_state.value=_state.value.copy(preview=result.data.preview)}
                    is Result.Error -> {retainFile=result.error!=AuthError.NoActiveSession;_state.value=_state.value.copy(error=result.error)}
                }
            } catch(cancelled: CancellationException) {
                if(stillCurrent(token,session)) _state.value=_state.value.copy(notice=RestoreNotice.Interrupted)
                throw cancelled
            } catch(_: Exception) {if(stillCurrent(token,session)) _state.value=_state.value.copy(error=UnexpectedError())}
            finally {
                secret.fill('\u0000')
                if(retainFile && stillCurrent(token,session) && !_state.value.cancelling) {
                    envelope=bytes;_state.value=_state.value.copy(fileSelected=true,fileBytes=bytes.size)
                } else bytes.fill(0)
                finished(token)
            }
        }
        job?.invokeOnCompletion {secret.fill('\u0000');if(envelope!==bytes) bytes.fill(0)}
    }

    fun validateConfirmation(): Boolean {
        if(!ready() || staged==null) return false
        val state=_state.value
        val valid=state.appendAcknowledged && (state.preview?.requiresLegacyCatalogueAcknowledgement!=true || state.legacyAcknowledged)
        _state.value=state.copy(acknowledgementError=!valid)
        return valid
    }
    fun confirmRestore() {
        if(!validateConfirmation()) return
        val session=currentSession() ?: run {cancel();return}
        val ticket=staged ?: return
        val legacy=_state.value.legacyAcknowledged
        staged=null;discardPrivate()
        val token=++generation
        _state.value=RestoreUiState(busy=true,phase=RestorePhase.Importing)
        job=viewModelScope.launch(start=CoroutineStart.UNDISPATCHED) {
            var commitInvoked=false
            try {
                if(!allowed(session)) {if(stillCurrent(token,session)) _state.value=_state.value.copy(error=AuthError.NoActiveSession);return@launch}
                commitInvoked=true
                val result=engine.commit(ticket,legacy)
                currentCoroutineContext().ensureActive()
                if(!stillCurrent(token,session)) return@launch
                when(result) {
                    is Result.Success -> _state.value=_state.value.copy(notice=RestoreNotice.Restored,outcome=result.data)
                    is Result.Error -> _state.value=_state.value.copy(error=result.error)
                }
            } catch(cancelled: CancellationException) {
                if(stillCurrent(token,session)) _state.value=_state.value.copy(notice=if(commitInvoked) RestoreNotice.OutcomeUnknown else RestoreNotice.Interrupted)
                throw cancelled
            } catch(_: Exception) {
                if(stillCurrent(token,session)) _state.value=_state.value.copy(notice=if(commitInvoked) RestoreNotice.OutcomeUnknown else RestoreNotice.Interrupted)
            } finally {finished(token)}
        }
    }
    fun cancel() {
        discardPrivate()
        if(_state.value.busy) {_state.value=_state.value.copy(passphrase="",preview=null,appendAcknowledged=false,legacyAcknowledged=false,cancelling=true);job?.cancel()}
        else {_state.value=RestoreUiState(notice=RestoreNotice.Cancelled);boundSession=null}
    }
    fun onBackground() {
        // A system picker may stop the host. It must not be mistaken for leaving the restore flow.
        if(_state.value.phase==RestorePhase.Selecting || _state.value.phase==RestorePhase.Importing) {
            _state.value=_state.value.copy(passphrase="");return
        }
        if(_state.value.busy) cancel()
        else {discardPrivate();_state.value=RestoreUiState();boundSession=null}
    }
    override fun onCleared() {generation++;discardPrivate();boundSession=null;_state.value=RestoreUiState();super.onCleared()}
}

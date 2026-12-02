package com.rncoding.testvineshield.core.presentation.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rncoding.testvineshield.core.domain.auth.*
import com.rncoding.testvineshield.core.domain.backup.*
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.domain.security.SessionManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class BackupPhase { Preparing, Saving }
internal enum class BackupNotice { Saved, Cancelled, Interrupted }
internal data class BackupUiState(
    val passphrase: String = "", val confirmation: String = "", val acknowledged: Boolean = false,
    val passphraseError: Boolean = false, val confirmationError: Boolean = false,
    val acknowledgementError: Boolean = false, val busy: Boolean = false, val cancelling: Boolean = false,
    val phase: BackupPhase? = null, val notice: BackupNotice? = null,
    val error: AppError? = null, val saveFailed: Boolean = false
)

internal class BackupViewModel(
    private val ownerId: Long,
    private val auth: AuthSessionCoordinator,
    private val sessions: SessionManager,
    private val prepare: PrepareEncryptedBackupUseCase
) : ViewModel() {
    private val _state = MutableStateFlow(BackupUiState())
    val state = _state.asStateFlow()
    private var job: Job? = null
    private var savingSession: AuthState.Authenticated? = null

    init {
        viewModelScope.launch {
            auth.authState.collect { current ->
                if (current !is AuthState.Authenticated || current.user.userId != ownerId ||
                    (savingSession != null && current !== savingSession)) {
                    clearSecrets()
                    job?.cancel()
                }
            }
        }
    }
    fun onPassphrase(value: String) { if (!_state.value.busy) _state.value = _state.value.copy(
        passphrase = value.take(1025), passphraseError = false, confirmationError = false, notice = null, error = null, saveFailed = false) }
    fun onConfirmation(value: String) { if (!_state.value.busy) _state.value = _state.value.copy(
        confirmation = value.take(1025), confirmationError = false, notice = null, error = null, saveFailed = false) }
    fun onAcknowledged(value: Boolean) { if (!_state.value.busy) _state.value = _state.value.copy(
        acknowledged = value, acknowledgementError = false, notice = null, error = null, saveFailed = false) }

    /** Called before opening the confirmation dialog, and checked again on Confirm. */
    fun validate(): Boolean {
        if (_state.value.busy) return false
        val current = _state.value
        val secret = current.passphrase.toCharArray()
        val valid = try { BackupPassphrasePolicy.isValid(secret, creating = true) } finally { secret.fill('\u0000') }
        val matches = current.passphrase == current.confirmation
        _state.value = current.copy(passphraseError = !valid, confirmationError = !matches,
            acknowledgementError = !current.acknowledged, notice = null, error = null, saveFailed = false)
        return valid && matches && current.acknowledged
    }
    fun save(saver: BackupDocumentSaver) {
        if (!validate()) return
        val session = auth.authState.value as? AuthState.Authenticated
        if (session == null || session.user.userId != ownerId) {
            clearSecrets(); _state.value = _state.value.copy(error = AuthError.NoActiveSession); return
        }
        val secret = _state.value.passphrase.toCharArray()
        savingSession = session
        // Immediate guard, and no secret strings retained in observable state while working.
        _state.value = BackupUiState(busy = true, phase = BackupPhase.Preparing)
        job = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var document: PreparedBackupDocument? = null
            try {
                if (!allowed(session)) { _state.value = _state.value.copy(notice = BackupNotice.Interrupted); return@launch }
                when (val result = prepare(secret)) {
                    is Result.Error -> _state.value = _state.value.copy(error = result.error)
                    is Result.Success -> {
                        document = result.data
                        secret.fill('\u0000')
                        if (!allowed(session)) { _state.value = _state.value.copy(notice = BackupNotice.Interrupted); return@launch }
                        _state.value = _state.value.copy(phase = BackupPhase.Saving)
                        val saved = saver.save(result.data) { allowed(session) }
                        currentCoroutineContext().ensureActive()
                        if (auth.authState.value !== session || (saved == BackupSaveResult.Saved && !allowed(session))) {
                            _state.value = _state.value.copy(notice = BackupNotice.Interrupted)
                        } else when (saved) {
                            BackupSaveResult.Saved -> _state.value = _state.value.copy(notice = BackupNotice.Saved)
                            BackupSaveResult.Cancelled -> _state.value = _state.value.copy(notice = BackupNotice.Cancelled)
                            BackupSaveResult.Interrupted -> _state.value = _state.value.copy(notice = BackupNotice.Interrupted)
                            BackupSaveResult.Failed -> _state.value = _state.value.copy(saveFailed = true)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                _state.value = _state.value.copy(notice = BackupNotice.Interrupted)
                throw cancelled
            } catch (_: Exception) { _state.value = _state.value.copy(error = UnexpectedError()) }
            finally {
                secret.fill('\u0000'); document?.content?.fill(0)
                savingSession = null
                _state.value = _state.value.copy(busy = false, cancelling = false, phase = null)
            }
        }
        // Also clear if the owning scope was already cancelled before the coroutine could run.
        job?.invokeOnCompletion { secret.fill('\u0000') }
    }
    private suspend fun allowed(session: AuthState.Authenticated): Boolean {
        if (auth.authState.value !== session || session.user.userId != ownerId) return false
        val status = sessions.getSessionState()
        if (status !is Result.Success || status.data != SessionState.Active) {
            auth.checkSession()
            return false
        }
        return auth.authState.value === session
    }
    fun clearSecrets() { _state.value = _state.value.copy(passphrase = "", confirmation = "", acknowledged = false) }
    fun cancel() {
        clearSecrets()
        if (_state.value.busy) _state.value = _state.value.copy(cancelling = true)
        job?.cancel()
    }
}

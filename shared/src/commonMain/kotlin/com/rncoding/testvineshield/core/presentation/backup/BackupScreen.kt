package com.rncoding.testvineshield.core.presentation.backup

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rncoding.testvineshield.core.presentation.components.*
import com.rncoding.testvineshield.core.presentation.error.localizedAppErrorMessage
import com.rncoding.testvineshield.core.presentation.root.LocalUserActivity
import com.rncoding.testvineshield.core.presentation.root.userAction
import com.rncoding.testvineshield.resources.*
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun BackupScreenRoot(ownerId: Long, onBack: () -> Unit, onBusyChanged: (Boolean) -> Unit = {}, onRestore: () -> Unit = {}) {
    val vm = koinViewModel<BackupViewModel>(key = "backup-$ownerId", parameters = { parametersOf(ownerId) })
    val state by vm.state.collectAsStateWithLifecycle()
    val saver = rememberBackupDocumentSaver()
    val activity = LocalUserActivity.current
    val keyboard = LocalSoftwareKeyboardController.current
    var confirm by remember { mutableStateOf(false) } // Never saved with navigation/process state.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(vm, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            // Picker presentation may stop the host. Clear drafts without cancelling an authorized save.
            if (event == Lifecycle.Event.ON_STOP) vm.clearSecrets()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); vm.cancel(); onBusyChanged(false) }
    }
    DisposableEffect(state.busy) {
        onBusyChanged(state.busy)
        onDispose { onBusyChanged(false) }
    }
    LaunchedEffect(state.acknowledged, state.passphrase.isEmpty()) {
        if (!state.acknowledged || state.passphrase.isEmpty()) confirm = false
    }
    Scaffold(topBar = { RecordTopBar(stringResource(Res.string.backup_title),
        { if (!vm.state.value.busy) onBack() }, !state.busy) }) { padding ->
        Column(Modifier.padding(padding).fillMaxHeight().widthIn(max = 720.dp).fillMaxWidth()
            .imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(enabled = !state.busy, modifier = Modifier.fillMaxWidth(), onClick = userAction(onRestore)) {
                Text(stringResource(Res.string.restore_title))
            }
            InfoHelp(title = stringResource(Res.string.backup_scope_title), text = stringResource(Res.string.backup_scope_help))
            OutlinedTextField(
                value = state.passphrase, onValueChange = { activity(); vm.onPassphrase(it) },
                label = { Text(stringResource(Res.string.backup_passphrase)) },
                trailingIcon = { InfoButton(stringResource(Res.string.backup_passphrase), stringResource(Res.string.backup_passphrase_help)) },
                visualTransformation = PasswordVisualTransformation(), singleLine = true, enabled = !state.busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                isError = state.passphraseError,
                supportingText = { if (state.passphraseError) Text(stringResource(Res.string.backup_passphrase_rules)) },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = state.confirmation, onValueChange = { activity(); vm.onConfirmation(it) },
                label = { Text(stringResource(Res.string.backup_confirm_passphrase)) },
                visualTransformation = PasswordVisualTransformation(), singleLine = true, enabled = !state.busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                isError = state.confirmationError,
                supportingText = { if (state.confirmationError) Text(stringResource(Res.string.backup_passphrases_mismatch)) },
                modifier = Modifier.fillMaxWidth()
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = state.acknowledged, onCheckedChange = { activity(); vm.onAcknowledged(it) }, enabled = !state.busy)
                Text(stringResource(Res.string.backup_acknowledge), Modifier.weight(1f))
            }
            if (state.acknowledgementError) Text(stringResource(Res.string.backup_acknowledgement_required), color = MaterialTheme.colorScheme.error)
            InfoHelp(title = stringResource(Res.string.backup_destination_title), text = stringResource(Res.string.backup_destination_help))
            Button(enabled = !state.busy, modifier = Modifier.fillMaxWidth(), onClick = userAction {
                if (vm.validate()) { keyboard?.hide(); confirm = true }
            }) { Text(stringResource(Res.string.backup_create_action)) }
            if (state.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(when {
                    state.cancelling -> Res.string.backup_cancelling
                    state.phase == BackupPhase.Saving -> Res.string.backup_choosing_destination
                    else -> Res.string.backup_preparing
                }))
                OutlinedButton(enabled = !state.cancelling, modifier = Modifier.fillMaxWidth(), onClick = userAction(vm::cancel)) {
                    Text(stringResource(Res.string.cancel_action))
                }
            }
            state.error?.let { Text(localizedAppErrorMessage(it), color = MaterialTheme.colorScheme.error) }
            if (state.saveFailed) Text(stringResource(Res.string.backup_save_failed), color = MaterialTheme.colorScheme.error)
            state.notice?.let { notice -> Text(stringResource(when (notice) {
                BackupNotice.Saved -> Res.string.backup_saved
                BackupNotice.Cancelled -> Res.string.backup_save_cancelled
                BackupNotice.Interrupted -> Res.string.backup_save_interrupted
            })) }
        }
    }
    if (confirm && !state.busy) AlertDialog(
        onDismissRequest = userAction { confirm = false },
        title = { Text(stringResource(Res.string.backup_confirm_title)) },
        text = { Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
            Text(stringResource(Res.string.backup_confirm_help))
        } },
        confirmButton = { TextButton(onClick = userAction {
            confirm = false
            vm.save(saver)
            onBusyChanged(vm.state.value.busy)
        }) { Text(stringResource(Res.string.backup_create_action)) } },
        dismissButton = { TextButton(onClick = userAction { confirm = false }) { Text(stringResource(Res.string.cancel_action)) } }
    )
}

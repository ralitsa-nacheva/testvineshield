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
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.presentation.components.*
import com.rncoding.testvineshield.core.presentation.error.localizedAppErrorMessage
import com.rncoding.testvineshield.core.presentation.root.LocalUserActivity
import com.rncoding.testvineshield.core.presentation.root.userAction
import com.rncoding.testvineshield.resources.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun RestoreScreenRoot(ownerId: Long,onBack: () -> Unit,onBusyChanged: (Boolean) -> Unit = {}) {
    val vm=koinViewModel<RestoreViewModel>(key="restore-$ownerId",parameters={parametersOf(ownerId)})
    val state by vm.state.collectAsStateWithLifecycle()
    val reader=rememberBackupDocumentReader()
    val activity=LocalUserActivity.current
    val keyboard=LocalSoftwareKeyboardController.current
    var confirm by remember {mutableStateOf(false)}
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    DisposableEffect(vm,lifecycle) {
        val observer=LifecycleEventObserver { _,event -> if(event==Lifecycle.Event.ON_STOP) {confirm=false;vm.onBackground()} }
        lifecycle.addObserver(observer)
        onDispose {lifecycle.removeObserver(observer);vm.cancel();onBusyChanged(false)}
    }
    DisposableEffect(state.busy) {onBusyChanged(state.busy);onDispose {onBusyChanged(false)}}
    LaunchedEffect(state.preview,state.busy) {if(state.preview==null || state.busy) confirm=false}
    Scaffold(topBar={RecordTopBar(stringResource(Res.string.restore_title),{if(!vm.state.value.busy) onBack()},!state.busy)}) {padding ->
        Column(Modifier.padding(padding).fillMaxHeight().widthIn(max=720.dp).fillMaxWidth().imePadding()
            .verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text(stringResource(Res.string.restore_scope_help))
            InfoHelp(title=stringResource(Res.string.restore_safety_title),text=stringResource(Res.string.restore_safety_help))
            Text(stringResource(Res.string.restore_picker_cancel_help))
            OutlinedButton(enabled=!state.busy,modifier=Modifier.fillMaxWidth(),onClick=userAction {confirm=false;keyboard?.hide();vm.select(reader);onBusyChanged(vm.state.value.busy)}) {
                Text(stringResource(Res.string.restore_select_file))
            }
            if(state.fileSelected && !state.busy) {
                Text(stringResource(Res.string.restore_file_selected))
                OutlinedTextField(value=state.passphrase,onValueChange={activity();vm.onPassphrase(it)},
                    label={Text(stringResource(Res.string.backup_passphrase))},
                    trailingIcon={InfoButton(stringResource(Res.string.backup_passphrase),stringResource(Res.string.restore_passphrase_help))},
                    visualTransformation=PasswordVisualTransformation(),singleLine=true,
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password,imeAction=ImeAction.Done),
                    isError=state.passphraseError,supportingText={if(state.passphraseError) Text(stringResource(Res.string.restore_passphrase_required))},
                    modifier=Modifier.fillMaxWidth())
                Button(modifier=Modifier.fillMaxWidth(),onClick=userAction {keyboard?.hide();vm.validateArchive();onBusyChanged(vm.state.value.busy)}) {
                    Text(stringResource(Res.string.restore_preview_action))
                }
                OutlinedButton(modifier=Modifier.fillMaxWidth(),onClick=userAction {keyboard?.hide();vm.cancel()}) {
                    Text(stringResource(Res.string.restore_clear_file))
                }
            }
            state.preview?.let {preview ->
                Text(stringResource(Res.string.restore_preview_title),style=MaterialTheme.typography.titleMedium)
                val captured=remember(preview.capturedAtMillis) {runCatching {
                    Instant.fromEpochMilliseconds(preview.capturedAtMillis).toLocalDateTime(TimeZone.currentSystemDefault()).date.toString()
                }.getOrNull()}
                Text(if(captured==null) stringResource(Res.string.restore_unknown_date) else stringResource(Res.string.restore_created_on,captured))
                Text(stringResource(Res.string.restore_vineyard_count,preview.vineyardCount))
                Text(stringResource(Res.string.restore_record_count,preview.recordCount))
                Text(stringResource(Res.string.restore_custom_counts,preview.customDiseaseCount,preview.customSymptomCount))
                Text(stringResource(Res.string.restore_preview_lifetime))
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(state.appendAcknowledged,{activity();vm.onAppendAcknowledged(it)})
                    Text(stringResource(Res.string.restore_append_ack),Modifier.weight(1f))
                }
                if(preview.requiresLegacyCatalogueAcknowledgement) {
                    Text(stringResource(Res.string.restore_legacy_warning),color=MaterialTheme.colorScheme.error)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(state.legacyAcknowledged,{activity();vm.onLegacyAcknowledged(it)})
                        Text(stringResource(Res.string.restore_legacy_ack),Modifier.weight(1f))
                    }
                }
                if(state.acknowledgementError) Text(stringResource(Res.string.restore_ack_required),color=MaterialTheme.colorScheme.error)
                Button(modifier=Modifier.fillMaxWidth(),enabled=!state.busy,onClick=userAction {
                    if(vm.validateConfirmation()) confirm=true
                }) {Text(stringResource(Res.string.restore_confirm_action))}
                TextButton(onClick=userAction(vm::cancel)) {Text(stringResource(Res.string.restore_discard_preview))}
            }
            if(state.busy) {
                if(state.phase!=RestorePhase.Selecting) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(when {
                    state.cancelling -> Res.string.backup_cancelling
                    state.phase==RestorePhase.Selecting -> Res.string.restore_selecting
                    state.phase==RestorePhase.Reading -> Res.string.restore_reading
                    state.phase==RestorePhase.Importing -> Res.string.restore_importing
                    else -> Res.string.restore_validating
                }))
                // The system picker owns its Back/Cancel controls while it covers this screen.
                if(state.phase!=RestorePhase.Selecting) {
                    OutlinedButton(enabled=!state.cancelling,modifier=Modifier.fillMaxWidth(),onClick=userAction(vm::cancel)) {
                        Text(stringResource(Res.string.cancel_action))
                    }
                }
            }
            state.error?.let {error ->
                Text(localizedAppErrorMessage(error),color=MaterialTheme.colorScheme.error)
                if(error is BackupImportError && error.reason==BackupImportFailure.Conflict) Text(stringResource(Res.string.restore_conflict_help))
            }
            if(state.readFailed) Text(stringResource(Res.string.restore_read_failed),color=MaterialTheme.colorScheme.error)
            state.notice?.let {notice ->
                if(notice==RestoreNotice.Restored) {
                    state.outcome?.let {Text(stringResource(Res.string.restore_success,it.vineyardCount,it.insertedRecordCount))}
                    Button(modifier=Modifier.fillMaxWidth(),onClick=userAction(onBack)) {Text(stringResource(Res.string.restore_done))}
                } else Text(stringResource(when(notice) {
                    RestoreNotice.Cancelled -> Res.string.restore_cancelled
                    RestoreNotice.Interrupted -> Res.string.restore_interrupted
                    else -> Res.string.restore_outcome_unknown
                }))
            }
        }
    }
    if(confirm && state.preview!=null && !state.busy) AlertDialog(
        onDismissRequest=userAction {confirm=false},title={Text(stringResource(Res.string.restore_confirm_title))},
        text={Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState())) {Text(stringResource(Res.string.restore_confirm_help))}},
        confirmButton={TextButton(onClick=userAction {confirm=false;vm.confirmRestore();onBusyChanged(vm.state.value.busy)}) {Text(stringResource(Res.string.restore_confirm_action))}},
        dismissButton={TextButton(onClick=userAction {confirm=false}) {Text(stringResource(Res.string.cancel_action))}}
    )
}

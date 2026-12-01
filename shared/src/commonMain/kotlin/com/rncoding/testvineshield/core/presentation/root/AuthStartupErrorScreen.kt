package com.rncoding.testvineshield.core.presentation.root

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.rncoding.testvineshield.core.domain.auth.canDiscardSavedSession
import com.rncoding.testvineshield.core.domain.error.AppError
import com.rncoding.testvineshield.core.presentation.components.InfoHelp
import com.rncoding.testvineshield.core.presentation.error.localizedAppErrorMessage
import com.rncoding.testvineshield.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
fun AuthStartupErrorScreen(
    error: AppError,
    onRetry: () -> Unit,
    onDiscardSession: (() -> Unit)? = null,
    isBusy: Boolean = false,
    operationError: AppError? = null
) {
    // A changed failure or recreated screen requires a fresh explicit confirmation.
    var confirmDiscard by remember(error) { mutableStateOf(false) }
    val canDiscard = onDiscardSession != null && canDiscardSavedSession(error)
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(stringResource(Res.string.startup_unable))
        Text(localizedAppErrorMessage(error))
        operationError?.let { Text(localizedAppErrorMessage(it)) }
        Button(onClick = userAction(onRetry), enabled = !isBusy) {
            Text(stringResource(Res.string.retry))
        }
        if (canDiscard) {
            InfoHelp(
                text = stringResource(Res.string.session_recovery_help),
                title = stringResource(Res.string.session_recovery_action)
            )
            Button(onClick = userAction { confirmDiscard = true }, enabled = !isBusy) {
                Text(stringResource(Res.string.session_recovery_action))
            }
        }
    }
    if (confirmDiscard && canDiscard) {
        AlertDialog(
            onDismissRequest = { if (!isBusy) confirmDiscard = false },
            title = { Text(stringResource(Res.string.session_recovery_title)) },
            // The consequence of this action stays visible in its confirmation dialog.
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(Res.string.session_recovery_confirm))
            } },
            confirmButton = {
                TextButton(enabled = !isBusy, onClick = userAction {
                    confirmDiscard = false
                    onDiscardSession?.invoke()
                }) { Text(stringResource(Res.string.session_recovery_action)) }
            },
            dismissButton = {
                TextButton(enabled = !isBusy, onClick = userAction { confirmDiscard = false }) {
                    Text(stringResource(Res.string.cancel_action))
                }
            }
        )
    }
}

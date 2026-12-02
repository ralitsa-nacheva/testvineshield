package com.rncoding.testvineshield.core.presentation.account

import com.rncoding.testvineshield.core.presentation.components.InfoHelp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import com.rncoding.testvineshield.resources.*
import org.jetbrains.compose.resources.stringResource
import com.rncoding.testvineshield.core.presentation.language.AppLanguageSelector
import androidx.compose.runtime.Composable
import com.rncoding.testvineshield.core.presentation.root.LocalUserActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.rncoding.testvineshield.core.presentation.root.userAction
import com.rncoding.testvineshield.core.presentation.root.userActivity
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountScreen(
    uiState: AccountUiState,
    onBack: () -> Unit,
    onSecuritySettings: () -> Unit,
    onBackup: () -> Unit,
    onNewEmailChanged: (String) -> Unit,
    onCurrentPasswordChanged: (String) -> Unit,
    onNewPasswordChanged: (String) -> Unit,
    onConfirmNewPasswordChanged: (String) -> Unit,
    onUpdateAccount: () -> Unit,
    onLogout: () -> Unit,
    onDeleteAccount: () -> Unit,
    onClearError: () -> Unit
) {
    var showDeleteConfirmation by remember {
        mutableStateOf(false)
    }

    val isBusy =
        uiState.isUpdating ||
                uiState.isDeleting ||
                uiState.isLoggingOut

    val activity = LocalUserActivity.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(Res.string.account_title))
                },
                navigationIcon = {
                    TextButton(
                        onClick = userAction(onBack),
                        enabled = !isBusy
                    ) {
                        Text(stringResource(Res.string.back_action))
                    }
                }
            )
        }
    ) { paddingValues ->

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {

            OutlinedButton(
                onClick = userAction(onLogout),
                modifier = Modifier.fillMaxWidth(),
                enabled = !isBusy
            ) {
                Text(
                    if (uiState.isLoggingOut) {
                        stringResource(Res.string.account_logging_out)
                    } else {
                        stringResource(Res.string.account_logout)
                    }
                )
            }

            InfoHelp(title = stringResource(Res.string.account_logout), text = stringResource(Res.string.account_logout_help))

            OutlinedButton(onClick = userAction(onBackup), enabled = !isBusy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(Res.string.backup_title))
            }

            AppLanguageSelector(enabled = !isBusy)

            Text(stringResource(Res.string.account_information))

            OutlinedTextField(
                value = uiState.newEmail,
                onValueChange = { activity(); onNewEmailChanged(it) },
                modifier = Modifier.fillMaxWidth(),
                label = {
                    Text(stringResource(Res.string.auth_email))
                },
                singleLine = true,
                enabled = !isBusy
            )

            OutlinedTextField(
                value = uiState.currentPassword,
                onValueChange = { activity(); onCurrentPasswordChanged(it) },
                modifier = Modifier.fillMaxWidth(),
                label = {
                    Text(stringResource(Res.string.account_current_password))
                },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                enabled = !isBusy
            )

            OutlinedTextField(
                value = uiState.newPassword,
                onValueChange = { activity(); onNewPasswordChanged(it) },
                modifier = Modifier.fillMaxWidth(),
                label = {
                    Text(stringResource(Res.string.account_new_password))
                },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                enabled = !isBusy
            )

            OutlinedTextField(
                value = uiState.confirmNewPassword,
                onValueChange = { activity(); onConfirmNewPasswordChanged(it) },
                modifier = Modifier.fillMaxWidth(),
                label = {
                    Text(stringResource(Res.string.account_confirm_password))
                },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                enabled = !isBusy
            )

            Button(
                onClick = userAction(onUpdateAccount),
                modifier = Modifier.fillMaxWidth(),
                enabled = !isBusy
            ) {
                Text(
                    if (uiState.isUpdating) {
                        stringResource(Res.string.account_updating)
                    } else {
                        stringResource(Res.string.account_update)
                    }
                )
            }

            uiState.operationIssue?.let { issue ->
                Text(localizedAccountIssue(issue))

                TextButton(
                    onClick = userAction(onClearError)
                ) {
                    Text(stringResource(Res.string.dismiss_action))
                }
            }

            Spacer(
                modifier = Modifier.height(8.dp)
            )

            HorizontalDivider()

            Text(stringResource(Res.string.security_title))

            OutlinedButton(
                onClick = userAction(onSecuritySettings),
                modifier = Modifier.fillMaxWidth(),
                enabled = !isBusy
            ) {
                Text(stringResource(Res.string.security_settings))
            }

            Spacer(
                modifier = Modifier.height(8.dp)
            )

            HorizontalDivider()

            Text(stringResource(Res.string.account_actions))

            OutlinedButton(
                onClick = userAction {
                    showDeleteConfirmation = true
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !isBusy
            ) {
                Text(stringResource(Res.string.account_delete))
            }
        }
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            modifier = Modifier.userActivity(com.rncoding.testvineshield.core.presentation.root.LocalUserActivity.current),
            onDismissRequest = userAction {
                if (!uiState.isDeleting) {
                    showDeleteConfirmation = false
                }
            },
            title = {
                Text(stringResource(Res.string.account_delete_title))
            },
            text = {
                Text(
                    stringResource(Res.string.account_delete_warning)
                )
            },
            confirmButton = {
                TextButton(
                    onClick = userAction {
                        showDeleteConfirmation = false
                        onDeleteAccount()
                    },
                    enabled = !uiState.isDeleting
                ) {
                    Text(
                        if (uiState.isDeleting) {
                            stringResource(Res.string.deleting_action)
                        } else {
                            stringResource(Res.string.delete_record)
                        }
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = userAction {
                        showDeleteConfirmation = false
                    },
                    enabled = !uiState.isDeleting
                ) {
                    Text(stringResource(Res.string.cancel_action))
                }
            }
        )
    }
}

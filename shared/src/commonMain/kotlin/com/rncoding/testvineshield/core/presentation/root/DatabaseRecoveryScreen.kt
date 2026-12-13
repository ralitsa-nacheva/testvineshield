package com.rncoding.testvineshield.core.presentation.root

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.rncoding.testvineshield.core.domain.startup.DatabaseStartupIssue
import com.rncoding.testvineshield.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
fun DatabaseRecoveryScreen(issue:DatabaseStartupIssue) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Text(stringResource(Res.string.database_recovery_title))
        Text(stringResource(when(issue) {
            DatabaseStartupIssue.StorageAccess -> Res.string.database_recovery_storage
            DatabaseStartupIssue.KeyAccess -> Res.string.database_recovery_key
            DatabaseStartupIssue.Interrupted -> Res.string.database_recovery_interrupted
            DatabaseStartupIssue.InconsistentState -> Res.string.database_recovery_state
            DatabaseStartupIssue.Verification -> Res.string.database_recovery_verification
            DatabaseStartupIssue.Unexpected -> Res.string.database_recovery_unexpected
        }))
        Text(stringResource(Res.string.database_recovery_preserved))
        Text(stringResource(Res.string.database_recovery_restart))
        Text(stringResource(Res.string.database_recovery_support))
        SelectionContainer { Text(stringResource(Res.string.database_recovery_reference,issue.code)) }
    }
}

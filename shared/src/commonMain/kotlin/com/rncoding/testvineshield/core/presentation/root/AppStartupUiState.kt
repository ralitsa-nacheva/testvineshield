package com.rncoding.testvineshield.core.presentation.root

import com.rncoding.testvineshield.core.domain.startup.DatabaseStartupIssue

sealed interface AppStartupUiState {
    data object Loading : AppStartupUiState
    data object Ready : AppStartupUiState
    data object Failed : AppStartupUiState
    data class Recovery(val issue:DatabaseStartupIssue) : AppStartupUiState
}

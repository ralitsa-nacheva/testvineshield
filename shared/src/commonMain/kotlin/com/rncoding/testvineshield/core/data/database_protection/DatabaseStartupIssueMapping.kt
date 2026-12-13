package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.DatabaseRecoveryReason
import com.rncoding.testvineshield.core.domain.startup.DatabaseStartupIssue

internal fun databaseStartupIssue(outcome:DatabaseProtectionOutcome):DatabaseStartupIssue = when(outcome) {
    is DatabaseProtectionOutcome.VerifiedActive -> DatabaseStartupIssue.Unexpected
    is DatabaseProtectionOutcome.Recovery -> when(outcome.reason) {
        DatabaseRecoveryReason.StorageUnavailable -> DatabaseStartupIssue.StorageAccess
        DatabaseRecoveryReason.KeyUnavailable,DatabaseRecoveryReason.MissingKey -> DatabaseStartupIssue.KeyAccess
        else -> DatabaseStartupIssue.InconsistentState
    }
    is DatabaseProtectionOutcome.Stopped -> when(outcome.reason) {
        BootstrapStop.KeyUnavailable,BootstrapStop.MissingKey -> DatabaseStartupIssue.KeyAccess
        BootstrapStop.IncompleteCandidate,BootstrapStop.KeyCreationUncertain,BootstrapStop.JournalNotConfirmed,BootstrapStop.CleanupNotConfirmed -> DatabaseStartupIssue.Interrupted
        BootstrapStop.InvalidCopy,BootstrapStop.MigrationNotVerified,BootstrapStop.ActiveNotVerified -> DatabaseStartupIssue.Verification
        BootstrapStop.InvalidSessionState,BootstrapStop.ProgressLimit,BootstrapStop.OperationFailed -> DatabaseStartupIssue.Unexpected
    }
}

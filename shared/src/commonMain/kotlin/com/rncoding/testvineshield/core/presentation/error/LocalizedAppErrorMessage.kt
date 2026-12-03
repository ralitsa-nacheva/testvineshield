package com.rncoding.testvineshield.core.presentation.error

import androidx.compose.runtime.Composable
import com.rncoding.testvineshield.core.domain.error.*
import com.rncoding.testvineshield.core.presentation.user_auth.localizedAuthErrorMessage
import com.rncoding.testvineshield.core.presentation.vineyard_editor.localizedVineyardValidationError
import com.rncoding.testvineshield.resources.*
import org.jetbrains.compose.resources.stringResource

/** Resolve error identity at rendering time; unknown types receive a localized safe fallback. */
@Composable
internal fun localizedAppErrorMessage(error: AppError): String = when (error) {
    AppInitializationError -> stringResource(Res.string.startup_data_unavailable)
    is AuthError, is SecurityError, is ValidationError -> localizedAuthErrorMessage(error)
    is BackupImportError -> stringResource(when (error.reason) {
        BackupImportFailure.Conflict -> Res.string.backup_import_conflict
        BackupImportFailure.Expired -> Res.string.backup_import_expired
        BackupImportFailure.LegacyAcknowledgement -> Res.string.backup_import_legacy_ack
        BackupImportFailure.Unavailable -> Res.string.backup_import_unavailable
    })
    is BackupError -> stringResource(when (error.reason) {
        BackupFailure.CatalogueOwnership -> Res.string.backup_catalogue_ownership
        BackupFailure.InvalidPassphrase -> Res.string.backup_invalid_passphrase
        BackupFailure.InvalidData -> Res.string.backup_invalid_data
        BackupFailure.TooLarge -> Res.string.backup_too_large
        BackupFailure.CannotOpen -> Res.string.backup_cannot_open
        BackupFailure.Unavailable -> Res.string.backup_unavailable
    })
    is UnexpectedError -> stringResource(Res.string.error_unexpected)
    is DatabaseError -> localizedDatabaseError(error)
    is StorageError -> localizedStorageError(error)
    is NetworkError -> localizedNetworkError(error)
    is BlockError -> localizedBlockError(error)
    is VineyardValidationError -> localizedVineyardValidationError(error)
    is DiseaseError -> localizedDiseaseError(error)
    is HarvestError -> localizedHarvestError(error)
    is ActivityError -> if (error is ActivityError.InvalidInput && error.sprayReason != null) localizedSprayValidationError(error) else localizedActivityError(error)
    else -> stringResource(Res.string.error_action_failed)
}

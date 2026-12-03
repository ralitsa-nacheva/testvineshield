package com.rncoding.testvineshield.core.domain.error

enum class BackupImportFailure { Conflict, Expired, LegacyAcknowledgement, Unavailable }

data class BackupImportError(val reason: BackupImportFailure) : AppError {
    override val userMessage: String = when (reason) {
        BackupImportFailure.Conflict -> "A custom catalogue code already exists in this workspace. No records were imported."
        BackupImportFailure.Expired -> "This restore preview expired or was already used. Open the backup again."
        BackupImportFailure.LegacyAcknowledgement -> "Confirm that this older backup includes shared custom catalogue entries before importing."
        BackupImportFailure.Unavailable -> "The backup could not be imported. No partial import was saved."
    }
    override val debugMessage = "Backup import failed: ${reason.name}."
    override val cause: Throwable? = null
}

package com.rncoding.testvineshield.core.domain.error

enum class BackupFailure { InvalidPassphrase, InvalidData, TooLarge, CannotOpen, Unavailable, CatalogueOwnership }

data class BackupError(val reason: BackupFailure) : AppError {
    override val userMessage: String = when (reason) {
        BackupFailure.CatalogueOwnership -> "Some older catalogue entries need an ownership review before a complete private backup can be saved."
        BackupFailure.InvalidPassphrase -> "Choose a valid backup passphrase."
        BackupFailure.InvalidData -> "The backup data is invalid or unsupported."
        BackupFailure.TooLarge -> "This backup exceeds the supported size."
        BackupFailure.CannotOpen -> "The passphrase is incorrect or the backup is damaged."
        BackupFailure.Unavailable -> "Backup encryption is unavailable on this device."
    }
    override val debugMessage = "Backup operation failed: ${reason.name}."
    override val cause: Throwable? = null
}

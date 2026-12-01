package com.rncoding.testvineshield.core.domain.backup

/** Encrypted bytes <-> validated in-memory source snapshot. Neither method imports records. */
interface BackupArchiveCodec {
    suspend fun seal(snapshot: OwnedBackupSnapshot, passphrase: CharArray): ByteArray
    suspend fun open(envelope: ByteArray, passphrase: CharArray): OwnedBackupSnapshot
}

enum class BackupPayloadFailure { InvalidData, TooLarge }
class BackupPayloadException(val reason: BackupPayloadFailure) :
    IllegalArgumentException("Backup payload rejected: ${reason.name}.")

data class PreparedBackupDocument(
    val fileName: String,
    val mimeType: String,
    val content: ByteArray,
    val recordCount: Int
)

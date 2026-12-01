package com.rncoding.testvineshield.core.domain.backup

import com.rncoding.testvineshield.core.domain.error.AppError
import com.rncoding.testvineshield.core.domain.error.Result
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Internal logical payload, not a plaintext file-export API or a database restore instruction. */
@Serializable
sealed interface BackupValue {
    @Serializable @SerialName("null") data object Null : BackupValue
    @Serializable @SerialName("integer") data class Integer(val value: Long) : BackupValue
    @Serializable @SerialName("real") data class Real(val value: Double) : BackupValue
    @Serializable @SerialName("text") data class Text(val value: String) : BackupValue
}

@Serializable
data class BackupTable(val name: String, val columns: List<String>, val rows: List<List<BackupValue>>)

@Serializable
data class OwnedBackupSnapshot(
    val payloadVersion: Int = 1,
    val sourceRoomVersion: Int,
    // These are source-local identities; future restore must remap, never trust them as authorization.
    val sourceOwnerId: Long,
    val capturedAtMillis: Long,
    val tables: List<BackupTable>
)

interface BackupSnapshotRepository {
    suspend fun capture(ownerId: Long, capturedAtMillis: Long): Result<OwnedBackupSnapshot, AppError>
}

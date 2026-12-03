package com.rncoding.testvineshield.core.domain.backup

import com.rncoding.testvineshield.core.domain.error.AppError
import com.rncoding.testvineshield.core.domain.error.Result

/** Counts only; a preview never grants access to the staged rows. */
data class BackupImportPreview(
    val sourcePayloadVersion: Int,
    val capturedAtMillis: Long,
    val vineyardCount: Int,
    val recordCount: Int,
    val customDiseaseCount: Int,
    val customSymptomCount: Int,
    val requiresLegacyCatalogueAcknowledgement: Boolean
)

/** Opaque, process-local, single-use capability. Never serialize or persist it. */
abstract class StagedBackupImport internal constructor() {
    abstract val preview: BackupImportPreview
}

data class BackupImportOutcome(val vineyardCount: Int, val insertedRecordCount: Int)

interface BackupRestoreEngine {
    suspend fun stage(envelope: ByteArray, passphrase: CharArray): Result<StagedBackupImport, AppError>
    suspend fun commit(staged: StagedBackupImport, acknowledgeLegacyCatalogue: Boolean = false): Result<BackupImportOutcome, AppError>
}

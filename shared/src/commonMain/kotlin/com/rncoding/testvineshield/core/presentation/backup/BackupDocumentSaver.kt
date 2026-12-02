package com.rncoding.testvineshield.core.presentation.backup

import androidx.compose.runtime.Composable
import com.rncoding.testvineshield.core.domain.backup.PreparedBackupDocument
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class BackupSaveResult { Saved, Cancelled, Interrupted, Failed }

interface BackupDocumentSaver {
    /** Screen/window scoped. Must check mayWrite after selection and at native write boundaries. */
    suspend fun save(document: PreparedBackupDocument, mayWrite: suspend () -> Boolean): BackupSaveResult
}

@Composable
expect fun rememberBackupDocumentSaver(): BackupDocumentSaver

internal fun validBackupDocument(document: PreparedBackupDocument): Boolean =
    document.mimeType == "application/octet-stream" && document.fileName.length <= 96 &&
        Regex("vineshield-backup-[0-9]+\\.vshieldbackup").matches(document.fileName) &&
        document.content.size in 113..(64 * 1024 * 1024 + 113) &&
        document.content.copyOfRange(0, 8).contentEquals("VSHLDBK1".encodeToByteArray())

internal class BackupWriteRevoked : IllegalStateException()

/** Binary-only write loop. No UTF-8 conversion of encrypted content. */
internal suspend fun writeBackupChunks(
    bytes: ByteArray, mayWrite: suspend () -> Boolean,
    write: (ByteArray, Int, Int) -> Unit, flush: () -> Unit
) {
    var offset = 0
    while (offset < bytes.size) {
        currentCoroutineContext().ensureActive()
        if (!mayWrite()) throw BackupWriteRevoked()
        val count = minOf(256 * 1024, bytes.size - offset)
        write(bytes, offset, count)
        offset += count
    }
    if (!mayWrite()) throw BackupWriteRevoked()
    flush()
    currentCoroutineContext().ensureActive()
    if (!mayWrite()) throw BackupWriteRevoked()
}

package com.rncoding.testvineshield.core.presentation.backup

import androidx.compose.runtime.Composable

internal sealed interface BackupReadResult {
    data class Selected(val bytes: ByteArray) : BackupReadResult
    data object Cancelled : BackupReadResult
    data object Interrupted : BackupReadResult
    data object Failed : BackupReadResult
    data object TooLarge : BackupReadResult
    data object InvalidData : BackupReadResult
}
internal interface BackupDocumentReader {
    /** Window scoped. Permission is a fast thread-safe session/cancellation check, never a DB query. */
    suspend fun read(mayRead: () -> Boolean): BackupReadResult
}
/** Selection belongs to the system picker; reading starts only after it returns a document.
 * Original readers remain usable for injected test/legacy adapters. Native readers report progress. */
internal interface ProgressBackupDocumentReader : BackupDocumentReader {
    suspend fun readWithProgress(mayRead: () -> Boolean, onReading: () -> Unit): BackupReadResult
    override suspend fun read(mayRead: () -> Boolean): BackupReadResult = readWithProgress(mayRead, {})
}
@Composable
internal expect fun rememberBackupDocumentReader(): BackupDocumentReader

internal const val MAX_BACKUP_DOCUMENT_BYTES = 64 * 1024 * 1024 + 113
internal class BackupReadTooLarge : IllegalArgumentException()
internal class BackupReadInvalid : IllegalArgumentException()
internal class BackupReadRevoked : IllegalStateException()

/** No readBytes()/NSData whole-file allocation and no trusted provider-reported length.
 * The result is still ciphertext; envelope authentication happens in the restore engine.
 */
internal fun readBackupDocumentBytes(
    mayRead: () -> Boolean, checkCancellation: () -> Unit,
    read: (ByteArray) -> Int, maxBytes: Int = MAX_BACKUP_DOCUMENT_BYTES
): ByteArray {
    require(maxBytes in 113..MAX_BACKUP_DOCUMENT_BYTES)
    val buffer=ByteArray(minOf(256*1024,maxBytes+1))
    val chunks=mutableListOf<ByteArray>()
    var result: ByteArray? = null
    var delivered=false
    var total=0
    val prefix=ByteArray(8)
    var prefixSize=0
    try {
        fun permitted() { checkCancellation(); if(!mayRead()) throw BackupReadRevoked() }
        while(true) {
            permitted()
            val count=read(buffer)
            if(count==-1) break
            if(count<=0 || count>buffer.size) throw BackupReadInvalid()
            if(count>maxBytes-total) throw BackupReadTooLarge()
            for(i in 0 until minOf(count,8-prefixSize)) prefix[prefixSize++]=buffer[i]
            if(prefixSize==8 && !prefix.contentEquals("VSHLDBK1".encodeToByteArray())) throw BackupReadInvalid()
            chunks.add(buffer.copyOf(count));total+=count
        }
        permitted()
        if(total<113 || prefixSize!=8) throw BackupReadInvalid()
        val bytes=ByteArray(total).also { result=it }
        var offset=0
        for(chunk in chunks) { permitted();chunk.copyInto(bytes,offset);offset+=chunk.size }
        permitted();delivered=true;return bytes
    } finally { buffer.fill(0);prefix.fill(0);chunks.forEach { it.fill(0) };if(!delivered) result?.fill(0) }
}

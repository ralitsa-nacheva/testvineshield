package com.rncoding.testvineshield.core.data.backup

import com.rncoding.testvineshield.core.domain.backup.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** No plaintext temporary files, archive-supplied SQL or database writes. */
class BackupArchiveCodecImpl(private val cipher: BackupCipher) : BackupArchiveCodec {
    override suspend fun seal(snapshot: OwnedBackupSnapshot, passphrase: CharArray): ByteArray {
        if (passphrase.size > 1024) throw BackupCipherException(BackupCipherFailure.InvalidPassphrase)
        val secret = passphrase.copyOf()
        var plaintext: ByteArray? = null
        try {
            return withContext(Dispatchers.Default) {
                val context = currentCoroutineContext()
                val bytes = BackupPayloadCodec.encode(snapshot) { context.ensureActive() }.also { plaintext = it }
                cipher.seal(bytes, secret).also { context.ensureActive() }
            }
        } finally { plaintext?.fill(0); secret.fill('\u0000') }
    }
    override suspend fun open(envelope: ByteArray, passphrase: CharArray): OwnedBackupSnapshot {
        if (passphrase.size > 1024) throw BackupCipherException(BackupCipherFailure.InvalidPassphrase)
        val secret = passphrase.copyOf()
        var plaintext: ByteArray? = null
        try {
            return withContext(Dispatchers.Default) {
                val context = currentCoroutineContext()
                val bytes = cipher.open(envelope, secret).also { plaintext = it }
                BackupPayloadCodec.decode(bytes) { context.ensureActive() }.also { context.ensureActive() }
            }
        } finally { plaintext?.fill(0); secret.fill('\u0000') }
    }
}

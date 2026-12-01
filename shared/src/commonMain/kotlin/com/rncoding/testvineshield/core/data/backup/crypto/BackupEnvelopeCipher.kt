package com.rncoding.testvineshield.core.data.backup.crypto

import com.rncoding.testvineshield.core.domain.backup.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Binary v1 envelope using RFC7518 A256CBC-HS512, with PBKDF2-HMAC-SHA256.
 * No file I/O, JSON parsing, database writes or application/device key access.
 */
internal class BackupEnvelopeCipher(private val crypto: BackupCryptoProvider) : BackupCipher {
    override suspend fun seal(plaintext: ByteArray, passphrase: CharArray): ByteArray {
        checkSize(plaintext.size <= MAX_PAYLOAD)
        val password = passphrase.copyOf()
        var input: ByteArray? = null
        try {
            validatePassword(password, creating = true)
            val source = plaintext.copyOf().also { input = it }
            return withContext(Dispatchers.Default) {
                currentCoroutineContext().ensureActive()
                val salt = crypto.randomBytes(32)
                val iv = crypto.randomBytes(16)
                check(salt.size == 32 && iv.size == 16)
                val cipherLength = (source.size / 16 + 1) * 16
                val header = MAGIC + byteArrayOf(1) + uint32(ITERATIONS) + salt + uint32(cipherLength)
                withKeys(password, salt) { macKey, encryptionKey ->
                    val ciphertext = crypto.encrypt(encryptionKey, iv, source)
                    check(ciphertext.size == cipherLength)
                    val tag = tag(macKey, header, iv, ciphertext)
                    try { header + iv + ciphertext + tag } finally { tag.fill(0) }
                }.also { currentCoroutineContext().ensureActive() }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: BackupCipherException) { throw failure }
        catch (_: Exception) { throw BackupCipherException(BackupCipherFailure.ProviderUnavailable) }
        finally { password.fill('\u0000'); input?.fill(0) }
    }

    override suspend fun open(envelope: ByteArray, passphrase: CharArray): ByteArray {
        checkSize(envelope.size <= MAX_ENVELOPE)
        // Defensive copies avoid caller mutation while work is dispatched.
        val password = passphrase.copyOf()
        var input: ByteArray? = null
        var recovered: ByteArray? = null
        try {
            validatePassword(password, creating = false)
            val source = envelope.copyOf().also { input = it }
            return withContext(Dispatchers.Default) {
                currentCoroutineContext().ensureActive()
                format(source.size >= HEADER_BYTES + IV_BYTES + 16 + TAG_BYTES)
                format(source.copyOfRange(0, 8).contentEquals(MAGIC))
                format(source[8] == 1.toByte() && readUint32(source, 9) == ITERATIONS.toLong())
                val length = readUint32(source, 45)
                format(length in 16..MAX_CIPHERTEXT.toLong() && length % 16 == 0L)
                format(source.size.toLong() == HEADER_BYTES + IV_BYTES + length + TAG_BYTES)
                // No key derivation or ciphertext-dependent allocation before bounded header checks.
                val header = source.copyOfRange(0, HEADER_BYTES)
                val salt = source.copyOfRange(13, 45)
                val iv = source.copyOfRange(HEADER_BYTES, HEADER_BYTES + IV_BYTES)
                val ciphertext = source.copyOfRange(HEADER_BYTES + IV_BYTES, source.size - TAG_BYTES)
                val storedTag = source.copyOfRange(source.size - TAG_BYTES, source.size)
                withKeys(password, salt) { macKey, encryptionKey ->
                    val expected = tag(macKey, header, iv, ciphertext)
                    try {
                        if (!sameTag(expected, storedTag)) throw BackupCipherException(BackupCipherFailure.CannotOpen)
                    } finally { expected.fill(0); storedTag.fill(0) }
                    // Authenticate before invoking CBC decryption: never expose a padding oracle.
                    val plaintext = try { crypto.decrypt(encryptionKey, iv, ciphertext) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { throw BackupCipherException(BackupCipherFailure.CannotOpen) }
                    recovered = plaintext
                    if (plaintext.size > MAX_PAYLOAD) throw BackupCipherException(BackupCipherFailure.CannotOpen)
                    currentCoroutineContext().ensureActive()
                    plaintext
                }
            }
        } catch (cancelled: CancellationException) { recovered?.fill(0); throw cancelled }
        catch (failure: BackupCipherException) { recovered?.fill(0); throw failure }
        catch (_: Exception) { recovered?.fill(0); throw BackupCipherException(BackupCipherFailure.ProviderUnavailable) }
        finally { password.fill('\u0000'); input?.fill(0) }
    }

    private inline fun <T> withKeys(password: CharArray, salt: ByteArray, block: (ByteArray, ByteArray) -> T): T {
        val derived = crypto.derive(password, salt, ITERATIONS)
        var mac: ByteArray? = null
        var encryption: ByteArray? = null
        try {
            check(derived.size == 64)
            // RFC7518: first 32 octets MAC_KEY, last 32 octets ENC_KEY.
            val m = derived.copyOfRange(0, 32).also { mac = it }
            val e = derived.copyOfRange(32, 64).also { encryption = it }
            return block(m, e)
        } finally { derived.fill(0); mac?.fill(0); encryption?.fill(0) }
    }

    private fun tag(key: ByteArray, header: ByteArray, iv: ByteArray, ciphertext: ByteArray): ByteArray {
        // AL is the 64-bit, big-endian AAD bit count, as required by A256CBC-HS512.
        val al = ByteArray(8) { i -> ((header.size.toLong() * 8) ushr (56 - i * 8)).toByte() }
        val full = crypto.hmacSha512(key, listOf(header, iv, ciphertext, al))
        try { check(full.size == 64); return full.copyOfRange(0, TAG_BYTES) }
        finally { full.fill(0) }
    }

    private fun validatePassword(password: CharArray, creating: Boolean) {
        if (password.isEmpty() || password.size > 1024 || password.all { it.isWhitespace() })
            throw BackupCipherException(BackupCipherFailure.InvalidPassphrase)
        var points = 0
        var index = 0
        while (index < password.size) {
            val char = password[index++]
            if (char.isHighSurrogate()) {
                if (index >= password.size || !password[index++].isLowSurrogate())
                    throw BackupCipherException(BackupCipherFailure.InvalidPassphrase)
            } else if (char.isLowSurrogate()) throw BackupCipherException(BackupCipherFailure.InvalidPassphrase)
            points++
        }
        val utf8 = password.concatToString().encodeToByteArray()
        try {
            if (utf8.size > 1024 || (creating && points < 12))
                throw BackupCipherException(BackupCipherFailure.InvalidPassphrase)
        } finally { utf8.fill(0) }
        // No trimming, case folding or Unicode normalization: passphrase bytes are exact UTF-8.
    }

    private fun sameTag(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != TAG_BYTES || b.size != TAG_BYTES) return false
        var difference = 0
        for (i in 0 until TAG_BYTES) difference = difference or (a[i].toInt() xor b[i].toInt())
        return difference == 0
    }
    private fun format(valid: Boolean) { if (!valid) throw BackupCipherException(BackupCipherFailure.InvalidFormat) }
    private fun checkSize(valid: Boolean) { if (!valid) throw BackupCipherException(BackupCipherFailure.TooLarge) }
    private fun uint32(value: Int) = ByteArray(4) { i -> (value ushr (24 - i * 8)).toByte() }
    private fun readUint32(bytes: ByteArray, offset: Int): Long =
        (0 until 4).fold(0L) { value, i -> (value shl 8) or (bytes[offset + i].toLong() and 255) }

    internal companion object {
        private val MAGIC = "VSHLDBK1".encodeToByteArray()
        const val ITERATIONS = 600_000
        const val HEADER_BYTES = 49
        const val IV_BYTES = 16
        const val TAG_BYTES = 32
        const val MAX_PAYLOAD = 64 * 1024 * 1024
        const val MAX_CIPHERTEXT = MAX_PAYLOAD + 16
        const val MAX_ENVELOPE = HEADER_BYTES + IV_BYTES + MAX_CIPHERTEXT + TAG_BYTES
    }
}

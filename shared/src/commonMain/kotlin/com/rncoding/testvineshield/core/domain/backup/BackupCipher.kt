package com.rncoding.testvineshield.core.domain.backup

/** Encrypts opaque payload bytes only; opening an envelope is not permission to import its contents.
 * Callers own and must clear their passphrase buffers. Implementations clear their own copies.
 */
interface BackupCipher {
    suspend fun seal(plaintext: ByteArray, passphrase: CharArray): ByteArray
    suspend fun open(envelope: ByteArray, passphrase: CharArray): ByteArray
}

enum class BackupCipherFailure { InvalidPassphrase, InvalidFormat, TooLarge, CannotOpen, ProviderUnavailable }
class BackupCipherException(val reason: BackupCipherFailure) :
    IllegalArgumentException("Backup operation failed: ${reason.name}.")

package com.rncoding.testvineshield.core.data.backup.crypto

/** Standard OS primitives. No production deterministic random source or fallback algorithm. */
internal interface BackupCryptoProvider {
    fun randomBytes(count: Int): ByteArray
    fun derive(password: CharArray, salt: ByteArray, iterations: Int): ByteArray
    fun encrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray): ByteArray
    fun decrypt(key: ByteArray, iv: ByteArray, ciphertext: ByteArray): ByteArray
    fun hmacSha512(key: ByteArray, parts: List<ByteArray>): ByteArray
}

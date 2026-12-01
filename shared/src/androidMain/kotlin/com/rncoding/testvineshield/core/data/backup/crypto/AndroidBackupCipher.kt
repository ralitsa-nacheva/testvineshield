package com.rncoding.testvineshield.core.data.backup.crypto

import com.rncoding.testvineshield.core.domain.backup.BackupCipher
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class AndroidBackupCipher : BackupCipher by BackupEnvelopeCipher(AndroidBackupCrypto())

internal class AndroidBackupCrypto : BackupCryptoProvider {
    private val random = SecureRandom()
    override fun randomBytes(count: Int) = ByteArray(count).also { random.nextBytes(it) }
    override fun derive(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, 512)
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }
    override fun encrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray): ByteArray =
        cipher(Cipher.ENCRYPT_MODE, key, iv).doFinal(plaintext)
    override fun decrypt(key: ByteArray, iv: ByteArray, ciphertext: ByteArray): ByteArray =
        cipher(Cipher.DECRYPT_MODE, key, iv).doFinal(ciphertext)
    private fun cipher(mode: Int, key: ByteArray, iv: ByteArray) = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
        // JCE's PKCS5Padding name supplies PKCS#7 padding for AES's 16-byte block size.
        init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
    }
    override fun hmacSha512(key: ByteArray, parts: List<ByteArray>): ByteArray = Mac.getInstance("HmacSHA512").run {
        init(SecretKeySpec(key, "HmacSHA512"))
        parts.forEach { update(it) }
        doFinal()
    }
}

package com.rncoding.testvineshield.core.data.backup.crypto

import com.rncoding.testvineshield.core.domain.backup.BackupCipher
import kotlinx.cinterop.*
import platform.CommonCrypto.*
import platform.Security.SecRandomCopyBytes
import platform.Security.kSecRandomDefault
import platform.posix.memset

class IosBackupCipher : BackupCipher by BackupEnvelopeCipher(IosBackupCrypto())

@OptIn(ExperimentalForeignApi::class)
internal class IosBackupCrypto : BackupCryptoProvider {
    override fun randomBytes(count: Int): ByteArray = ByteArray(count).also { bytes ->
        require(count > 0)
        bytes.usePinned { check(SecRandomCopyBytes(kSecRandomDefault, count.convert(), it.addressOf(0)) == 0) }
    }
    override fun derive(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val bytes = password.concatToString().encodeToByteArray()
        val output = ByteArray(64)
        try {
            bytes.usePinned { p -> salt.usePinned { s -> output.usePinned { out ->
                val status = CCKeyDerivationPBKDF(kCCPBKDF2.convert(),
                    if (bytes.isEmpty()) null else p.addressOf(0), bytes.size.convert(),
                    s.addressOf(0).reinterpret(), salt.size.convert(), kCCPRFHmacAlgSHA256.convert(),
                    iterations.toUInt(), out.addressOf(0).reinterpret(), output.size.convert())
                check(status == 0) { "Backup key derivation unavailable." }
            } } }
            return output
        } catch (error: Throwable) { output.fill(0); throw error }
        finally { bytes.fill(0) }
    }
    override fun encrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray): ByteArray =
        crypt(kCCEncrypt.toUInt(), key, iv, plaintext)
    override fun decrypt(key: ByteArray, iv: ByteArray, ciphertext: ByteArray): ByteArray =
        crypt(kCCDecrypt.toUInt(), key, iv, ciphertext)

    private fun crypt(operation: UInt, key: ByteArray, iv: ByteArray, input: ByteArray): ByteArray {
        require(key.size == 32 && iv.size == 16)
        val output = ByteArray(input.size + 16)
        try {
            val count = memScoped {
                val moved = alloc<ULongVar>()
                moved.value = 0uL
                key.usePinned { k -> iv.usePinned { vector -> input.usePinned { source -> output.usePinned { target ->
                    val status = CCCrypt(operation, kCCAlgorithmAES.convert(), kCCOptionPKCS7Padding.convert(),
                        k.addressOf(0), key.size.convert(), vector.addressOf(0),
                        if (input.isEmpty()) null else source.addressOf(0), input.size.convert(),
                        target.addressOf(0), output.size.convert(), moved.ptr)
                    check(status == 0) { "Backup cipher operation unavailable." }
                } } } }
                check(moved.value <= output.size.toULong())
                moved.value.toInt()
            }
            return output.copyOf(count)
        } finally { output.fill(0) }
    }
    override fun hmacSha512(key: ByteArray, parts: List<ByteArray>): ByteArray {
        val output = ByteArray(64)
        try {
            memScoped {
                val context = alloc<CCHmacContext>()
                try {
                    key.usePinned { CCHmacInit(context.ptr, kCCHmacAlgSHA512.convert(), it.addressOf(0), key.size.convert()) }
                    for (part in parts) if (part.isNotEmpty()) part.usePinned {
                        CCHmacUpdate(context.ptr, it.addressOf(0), part.size.convert())
                    }
                    output.usePinned { CCHmacFinal(context.ptr, it.addressOf(0)) }
                } finally { memset(context.ptr, 0, sizeOf<CCHmacContext>().convert()) }
            }
            return output
        } catch (error: Throwable) { output.fill(0); throw error }
    }
}

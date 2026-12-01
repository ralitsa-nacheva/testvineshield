package com.rncoding.testvineshield.core.data.backup.crypto

import com.rncoding.testvineshield.core.domain.backup.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** Recording provider tests control flow only. Native suites test real cryptography. */
class BackupEnvelopePolicyTest {
    private val password = "sufficient test passphrase".toCharArray()
    private class RecordingProvider : BackupCryptoProvider {
        var derives = 0
        var decrypts = 0
        var cancel = false
        var failRandom = false
        var lastDerived = byteArrayOf()
        var lastEncryptionKey = byteArrayOf()
        override fun randomBytes(count: Int): ByteArray {
            check(!failRandom) { "Sensitive provider diagnostic must not escape." }
            return ByteArray(count)
        }
        override fun derive(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
            derives++
            if (cancel) throw CancellationException("cancelled")
            return ByteArray(64) { 1 }.also { lastDerived = it }
        }
        override fun encrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray): ByteArray {
            lastEncryptionKey = key
            return ByteArray((plaintext.size / 16 + 1) * 16)
        }
        override fun decrypt(key: ByteArray, iv: ByteArray, ciphertext: ByteArray): ByteArray {
            decrypts++; lastEncryptionKey = key
            return byteArrayOf(42)
        }
        override fun hmacSha512(key: ByteArray, parts: List<ByteArray>) = ByteArray(64)
    }
    private fun wire(): ByteArray = BackupEnvelopeVectors.hex(BackupEnvelopeVectors.values.first().envelopeHex).also {
        // Fake provider's expected tag is all zeros. Never used with production crypto.
        for (i in it.size - 32 until it.size) it[i] = 0
    }
    @Test fun weakInvalidUnicodeAndOverlongPassphrasesFailBeforeKdf() = runTest {
        val provider = RecordingProvider(); val cipher = BackupEnvelopeCipher(provider)
        for (pass in listOf("short".toCharArray(), "            ".toCharArray(), charArrayOf('\uD800'), CharArray(1025) { 'x' })) {
            assertEquals(BackupCipherFailure.InvalidPassphrase,
                assertFailsWith<BackupCipherException> { cipher.seal(byteArrayOf(), pass) }.reason)
        }
        assertEquals(0, provider.derives)
    }
    @Test fun malformedHeadersAndLengthsFailBeforeKdf() = runTest {
        val provider = RecordingProvider(); val cipher = BackupEnvelopeCipher(provider)
        val good = wire()
        val cases = listOf(byteArrayOf(), good.copyOf(good.size - 1), good + byteArrayOf(0)) +
            listOf(0, 8, 9, 45).map { offset -> good.copyOf().also { it[offset] = (it[offset].toInt() xor 1).toByte() } }
        for (bad in cases) assertEquals(BackupCipherFailure.InvalidFormat,
            assertFailsWith<BackupCipherException> { cipher.open(bad, password) }.reason)
        assertEquals(0, provider.derives)
    }
    @Test fun authenticationFailureNeverInvokesCbcDecrypt() = runTest {
        val provider = RecordingProvider(); val cipher = BackupEnvelopeCipher(provider)
        val bad = wire().also { it[it.lastIndex] = 1 }
        assertEquals(BackupCipherFailure.CannotOpen,
            assertFailsWith<BackupCipherException> { cipher.open(bad, password) }.reason)
        assertEquals(0, provider.decrypts)
        assertTrue(provider.lastDerived.all { it == 0.toByte() })
    }
    @Test fun providerFailureIsSanitizedWithoutDiagnosticCause() = runTest {
        val cipher = BackupEnvelopeCipher(RecordingProvider().apply { failRandom = true })
        val error = assertFailsWith<BackupCipherException> { cipher.seal(byteArrayOf(), password) }
        assertEquals(BackupCipherFailure.ProviderUnavailable, error.reason)
        assertNull(error.cause)
        assertFalse(error.message.orEmpty().contains("Sensitive"))
    }
    @Test fun cancellationStillPropagates() = runTest {
        val cipher = BackupEnvelopeCipher(RecordingProvider().apply { cancel = true })
        assertFailsWith<CancellationException> { cipher.open(wire(), password) }
    }
    @Test fun callersBuffersRemainOwnedByCallerAndDerivedCopiesAreCleared() = runTest {
        val provider = RecordingProvider(); val cipher = BackupEnvelopeCipher(provider)
        val plain = byteArrayOf(7, 8, 9); val before = password.copyOf()
        cipher.seal(plain, password)
        assertContentEquals(byteArrayOf(7, 8, 9), plain)
        assertContentEquals(before, password)
        assertTrue(provider.lastDerived.all { it == 0.toByte() })
        assertTrue(provider.lastEncryptionKey.all { it == 0.toByte() })
        val data = wire(); val dataBefore = data.copyOf()
        assertContentEquals(byteArrayOf(42), cipher.open(data, password))
        assertContentEquals(dataBefore, data)
    }
}

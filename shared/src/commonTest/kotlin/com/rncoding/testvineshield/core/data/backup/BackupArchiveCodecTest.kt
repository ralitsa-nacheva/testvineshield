package com.rncoding.testvineshield.core.data.backup

import com.rncoding.testvineshield.core.domain.backup.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class BackupArchiveCodecTest {
    /** Composition/cleanup probe only. Real encryption is exercised in the native suites. */
    private class RecordingCipher : BackupCipher {
        var plaintext = byteArrayOf()
        var secret = charArrayOf()
        var fail = false
        override suspend fun seal(plaintext: ByteArray, passphrase: CharArray): ByteArray {
            this.plaintext = plaintext; secret = passphrase
            if (fail) throw CancellationException("Test cancellation")
            return byteArrayOf(7)
        }
        override suspend fun open(envelope: ByteArray, passphrase: CharArray): ByteArray {
            secret = passphrase
            return plaintext
        }
    }
    @Test fun encodingPlaintextAndOwnedPassphraseCopyAreCleared() = runTest {
        val cipher = RecordingCipher(); val passphrase = "test passphrase".toCharArray()
        assertContentEquals(byteArrayOf(7), BackupArchiveCodecImpl(cipher).seal(BackupPayloadFixture.snapshot(), passphrase))
        assertTrue(cipher.plaintext.all { it == 0.toByte() })
        assertTrue(cipher.secret.all { it == '\u0000' })
        assertEquals("test passphrase", passphrase.concatToString())
    }
    @Test fun decodedBytesAreClearedOnBothSuccessAndInvalidData() = runTest {
        val cipher = RecordingCipher()
        val codec = BackupArchiveCodecImpl(cipher)
        cipher.plaintext = BackupPayloadCodec.encode(BackupPayloadFixture.snapshot())
        assertEquals(BackupPayloadFixture.snapshot(), codec.open(byteArrayOf(), "test passphrase".toCharArray()))
        assertTrue(cipher.plaintext.all { it == 0.toByte() })
        cipher.plaintext = "invalid data".encodeToByteArray()
        assertFailsWith<BackupPayloadException> { codec.open(byteArrayOf(), "test passphrase".toCharArray()) }
        assertTrue(cipher.plaintext.all { it == 0.toByte() })
        assertTrue(cipher.secret.all { it == '\u0000' })
    }
    @Test fun cancellationStillClearsIntermediatePlaintext() = runTest {
        val cipher = RecordingCipher().apply { fail = true }
        assertFailsWith<CancellationException> {
            BackupArchiveCodecImpl(cipher).seal(BackupPayloadFixture.snapshot(), "test passphrase".toCharArray())
        }
        assertTrue(cipher.plaintext.all { it == 0.toByte() })
        assertTrue(cipher.secret.all { it == '\u0000' })
    }
}

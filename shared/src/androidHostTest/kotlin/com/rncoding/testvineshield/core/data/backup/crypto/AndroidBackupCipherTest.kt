package com.rncoding.testvineshield.core.data.backup.crypto

import com.rncoding.testvineshield.core.domain.backup.*
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.*

class AndroidBackupCipherTest {
    @Test fun independentVectorsMatchJceIncludingUnicodeAndEmbeddedNul() = runTest {
        BackupEnvelopeVectors.assertVectors(AndroidBackupCrypto())
    }
    @Test fun wrongPassphraseAndModifiedAuthenticatedBytesCannotOpen() = runTest {
        val cipher = AndroidBackupCipher()
        val vector = BackupEnvelopeVectors.values[1]
        val data = BackupEnvelopeVectors.hex(vector.envelopeHex)
        val password = BackupEnvelopeVectors.hex(vector.passwordHex).decodeToString().toCharArray()
        assertEquals(BackupCipherFailure.CannotOpen,
            assertFailsWith<BackupCipherException> { cipher.open(data, "wrong backup passphrase".toCharArray()) }.reason)
        for (offset in listOf(13, 49, 65, data.lastIndex)) {
            val modified = data.copyOf().also { it[offset] = (it[offset].toInt() xor 1).toByte() }
            assertEquals(BackupCipherFailure.CannotOpen,
                assertFailsWith<BackupCipherException> { cipher.open(modified, password) }.reason)
        }
        password.fill('\u0000')
    }
    @Test fun productionEntropyChangesEnvelopeAndDoesNotNeedDeviceKeystore() = runTest {
        val password = "separate backup passphrase".toCharArray()
        val plain = "synthetic payload".encodeToByteArray()
        val first = AndroidBackupCipher().seal(plain, password)
        val second = AndroidBackupCipher().seal(plain, password)
        assertFalse(first.contentEquals(second))
        assertContentEquals(plain, AndroidBackupCipher().open(first, password))
        password.fill('\u0000')
    }
}

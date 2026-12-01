package com.rncoding.testvineshield.core.data.backup.crypto

import kotlinx.coroutines.runBlocking
import kotlin.test.*

class IosBackupCipherTest {
    @Test fun commonCryptoMatchesIndependentUnicodeAndBinaryVectors(): Unit = runBlocking {
        BackupEnvelopeVectors.assertVectors(IosBackupCrypto())
    }
    @Test fun independentInstancesRoundTripWithFreshRandomness(): Unit = runBlocking {
        val password = "independent backup passphrase".toCharArray()
        val plain = "Лозе 🌿".encodeToByteArray()
        try {
            val first = IosBackupCipher().seal(plain, password)
            val second = IosBackupCipher().seal(plain, password)
            assertFalse(first.contentEquals(second))
            assertContentEquals(plain, IosBackupCipher().open(first, password))
        } finally { password.fill('\u0000') }
    }
}

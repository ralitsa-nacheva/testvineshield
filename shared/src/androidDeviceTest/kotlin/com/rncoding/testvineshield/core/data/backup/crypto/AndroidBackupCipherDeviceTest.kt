package com.rncoding.testvineshield.core.data.backup.crypto

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import android.os.Build
import javax.crypto.SecretKeyFactory
import com.rncoding.testvineshield.core.domain.backup.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class AndroidBackupCipherDeviceTest {
    @Test @SdkSuppress(minSdkVersion = 26) fun actualAndroidProvidersMatchIndependentVectors(): Unit = runBlocking {
        BackupEnvelopeVectors.assertVectors(AndroidBackupCrypto())
    }
    @Test @SdkSuppress(minSdkVersion = 26) fun randomRoundTripUsesNoAccountOrDeviceKey(): Unit = runBlocking {
        val password = "independent backup passphrase".toCharArray()
        val plain = "Лозе 🌿".encodeToByteArray()
        try {
            val first = AndroidBackupCipher().seal(plain, password)
            val second = AndroidBackupCipher().seal(plain, password)
            assertFalse(first.contentEquals(second))
            assertContentEquals(plain, AndroidBackupCipher().open(first, password))
        } finally { password.fill('\u0000') }
    }
    @Test fun providerAvailabilityDoesNotTriggerAnAlgorithmDowngrade(): Unit = runBlocking {
        val available = runCatching { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256") }.isSuccess
        if (Build.VERSION.SDK_INT >= 26) assertTrue(available)
        val password = "independent backup passphrase".toCharArray()
        try {
            if (available) {
                val envelope = AndroidBackupCipher().seal(byteArrayOf(1), password)
                assertContentEquals(byteArrayOf(1), AndroidBackupCipher().open(envelope, password))
            } else {
                assertEquals(BackupCipherFailure.ProviderUnavailable,
                    assertFailsWith<BackupCipherException> { AndroidBackupCipher().seal(byteArrayOf(1), password) }.reason)
            }
        } finally { password.fill('\u0000') }
    }
}

package com.rncoding.testvineshield.core.data.backup

import com.rncoding.testvineshield.core.data.backup.crypto.AndroidBackupCipher
import com.rncoding.testvineshield.core.domain.backup.BackupCipherException
import com.rncoding.testvineshield.core.domain.backup.BackupCipherFailure
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.*

class EncryptedBackupPayloadIntegrationTest {
    @Test fun actualSnapshotRoundTripsThroughFreshJceCodecAndWrongPassphraseFails() = runTest {
        val source = BackupPayloadFixture.snapshot()
        val passphrase = "separate backup passphrase".toCharArray()
        try {
            val encrypted = BackupArchiveCodecImpl(AndroidBackupCipher()).seal(source, passphrase)
            assertEquals(source, BackupArchiveCodecImpl(AndroidBackupCipher()).open(encrypted, passphrase))
            assertEquals(BackupCipherFailure.CannotOpen, assertFailsWith<BackupCipherException> {
                BackupArchiveCodecImpl(AndroidBackupCipher()).open(encrypted, "incorrect backup passphrase".toCharArray())
            }.reason)
        } finally { passphrase.fill('\u0000') }
    }
}

package com.rncoding.testvineshield.core.presentation.backup

import com.rncoding.testvineshield.core.data.backup.crypto.BackupEnvelopeVectors
import com.rncoding.testvineshield.core.domain.backup.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class BackupSavePolicyTest {
    @Test fun passphraseUsesUnicodeScalarsAndUtf8ByteLimit() {
        assertFalse(BackupPassphrasePolicy.isValid("🌿".repeat(11).toCharArray(), true))
        assertTrue(BackupPassphrasePolicy.isValid("🌿".repeat(12).toCharArray(), true))
        assertTrue(BackupPassphrasePolicy.isValid("🌿".repeat(256).toCharArray(), true))
        assertFalse(BackupPassphrasePolicy.isValid("🌿".repeat(257).toCharArray(), true))
    }
    @Test fun passphraseRejectsBrokenUnicodeWhitespaceAndCreationTooShort() {
        assertFalse(BackupPassphrasePolicy.isValid(charArrayOf('\uD800'), false))
        assertFalse(BackupPassphrasePolicy.isValid("            ".toCharArray(), true))
        assertFalse(BackupPassphrasePolicy.isValid("short".toCharArray(), true))
        assertTrue(BackupPassphrasePolicy.isValid("short".toCharArray(), false))
    }
    @Test fun policyDoesNotMutateCallerPassphrase() {
        val input = " Exact passphrase 🌿 ".toCharArray(); val copy = input.copyOf()
        assertTrue(BackupPassphrasePolicy.isValid(input, true))
        assertContentEquals(copy, input)
    }
    @Test fun binaryChunksAreWrittenExactlyAndFlushed() = runTest {
        val bytes = ByteArray(600_000) { (it % 256).toByte() }
        val output = ByteArray(bytes.size); var written = 0; var flushed = false
        writeBackupChunks(bytes, { true }, { source, offset, count ->
            source.copyInto(output, written, offset, offset + count); written += count
        }, { flushed = true })
        assertContentEquals(bytes, output); assertTrue(flushed)
    }
    @Test fun revokedPermissionBeforeFirstWriteProducesNoBytes() = runTest {
        var writes = 0
        assertFailsWith<BackupWriteRevoked> { writeBackupChunks(byteArrayOf(1), { false }, { _, _, _ -> writes++ }, {}) }
        assertEquals(0, writes)
    }
    @Test fun revocationBetweenChunksStopsBeforeFlush() = runTest {
        var checks = 0; var written = 0; var flushed = false
        assertFailsWith<BackupWriteRevoked> {
            writeBackupChunks(ByteArray(600_000), { ++checks == 1 }, { _, _, count -> written += count }, { flushed = true })
        }
        assertEquals(256 * 1024, written); assertFalse(flushed)
    }
    @Test fun writeFailureDoesNotFlushOrBecomeSuccess() = runTest {
        var flushed = false
        assertFailsWith<IllegalStateException> {
            writeBackupChunks(byteArrayOf(1), { true }, { _, _, _ -> error("fixture failure") }, { flushed = true })
        }
        assertFalse(flushed)
    }
    @Test fun cancellationStillPropagates() = runTest {
        assertFailsWith<CancellationException> {
            writeBackupChunks(byteArrayOf(1), { throw CancellationException("Test cancellation") }, { _, _, _ -> fail("write") }, {})
        }
    }
    @Test fun validBinaryDescriptorAcceptsIndependentEncryptedFixture() {
        val bytes = BackupEnvelopeVectors.hex(BackupEnvelopeVectors.values.first().envelopeHex)
        assertTrue(validBackupDocument(PreparedBackupDocument("vineshield-backup-123.vshieldbackup", "application/octet-stream", bytes, 0)))
    }
    @Test fun unsafeFilenameWrongTypeOrEmptyDataIsRejected() {
        val bytes = BackupEnvelopeVectors.hex(BackupEnvelopeVectors.values.first().envelopeHex)
        val valid = PreparedBackupDocument("vineshield-backup-123.vshieldbackup", "application/octet-stream", bytes, 0)
        assertFalse(validBackupDocument(valid.copy(fileName = "../records")))
        assertFalse(validBackupDocument(valid.copy(mimeType = "text/plain")))
        assertFalse(validBackupDocument(valid.copy(content = byteArrayOf())))
    }
}

package com.rncoding.testvineshield.core.data.backup

import com.rncoding.testvineshield.core.domain.backup.*
import kotlinx.coroutines.CancellationException
import kotlin.test.*

class BackupPayloadCodecTest {
    private fun encoded() = BackupPayloadCodec.encode(BackupPayloadFixture.snapshot()).decodeToString()
    private fun reject(source: String) = assertFailsWith<BackupPayloadException> { BackupPayloadCodec.decode(source.encodeToByteArray()) }

    @Test fun writerAndStrictTypedReaderPreserveExactValues() {
        val source = BackupPayloadFixture.snapshot()
        assertEquals(source, BackupPayloadCodec.decode(BackupPayloadCodec.encode(source)))
        val payload = encoded()
        assertTrue(payload.contains(Long.MAX_VALUE.toString()))
        assertTrue(payload.contains("\\nline\\t\\\\"))
    }
    @Test fun explicitVersionAndKnownRootPropertiesAreRequired() {
        reject(encoded().replace("\"payloadVersion\":1,", ""))
        reject(encoded().replace("\"payloadVersion\":1", "\"payloadVersion\":2"))
        reject(encoded().replace("{\"payloadVersion\"", "{\"unknown\":0,\"payloadVersion\""))
    }
    @Test fun duplicateKeysIncludingEscapedAliasesAreRejected() {
        reject(encoded().replace("\"sourceOwnerId\":1", "\"sourceOwnerId\":1,\"sourceOwnerId\":2"))
        reject(encoded().replace("\"sourceOwnerId\":1", "\"sourceOwnerId\":1,\"sourceOwner\\u0049d\":2"))
        reject(encoded().replace("\"type\":\"integer\",\"value\":1}", "\"type\":\"integer\",\"value\":1,\"value\":2}"))
    }
    @Test fun invalidUtf8TruncationAndTrailingDataFail() {
        assertFailsWith<BackupPayloadException> { BackupPayloadCodec.decode(byteArrayOf(0xC3.toByte(), 0x28)) }
        reject(encoded().dropLast(1))
        reject(encoded() + "{}")
    }
    @Test fun deepContainersAndLongNumberTokensAreBoundedBeforeDecode() {
        assertEquals(BackupPayloadFailure.TooLarge, reject("[".repeat(13) + "]".repeat(13)).reason)
        reject(encoded().replace("\"capturedAtMillis\":123", "\"capturedAtMillis\":" + "9".repeat(65)))
    }
    @Test fun oversizeTextAndInvalidSourceGraphCannotBeEncoded() {
        val source = BackupPayloadFixture.snapshot()
        val vineyard = source.tables.single { it.name == "vineyard" }
        val row = vineyard.rows.single().toMutableList()
        row[vineyard.columns.indexOf("name")] = BackupValue.Text("x".repeat(256 * 1024 + 1))
        val large = source.copy(tables = source.tables.map { if (it.name == "vineyard") it.copy(rows = listOf(row)) else it })
        assertEquals(BackupPayloadFailure.TooLarge,
            assertFailsWith<BackupPayloadException> { BackupPayloadCodec.encode(large) }.reason)
        assertFailsWith<BackupPayloadException> { BackupPayloadCodec.encode(source.copy(sourceOwnerId = 2)) }
    }
    @Test fun dataTypesCannotBeCoercedOrUnknownCellsAccepted() {
        reject(encoded().replace("\"sourceOwnerId\":1", "\"sourceOwnerId\":\"1\""))
        reject(encoded().replace("\"type\":\"integer\"", "\"type\":\"unrecognized\""))
        reject(encoded().replace("\"type\":\"integer\",\"value\":1}", "\"type\":\"integer\",\"value\":\"1\"}"))
    }
    @Test fun cancellationIsNotConvertedToInvalidData() {
        assertFailsWith<CancellationException> { BackupPayloadCodec.encode(BackupPayloadFixture.snapshot()) { throw CancellationException("Test cancellation") } }
        val bytes = encoded().encodeToByteArray()
        assertFailsWith<CancellationException> { BackupPayloadCodec.decode(bytes) { throw CancellationException("Test cancellation") } }
    }
}

package com.rncoding.testvineshield.core.presentation.backup

import kotlinx.coroutines.CancellationException
import kotlin.test.*

class BackupDocumentReaderTest {
    private fun envelope(size: Int=129)=ByteArray(size) {it.toByte()}.also {"VSHLDBK1".encodeToByteArray().copyInto(it)}
    private fun read(bytes: ByteArray,chunk: Int=7,max: Int=256,permission: () -> Boolean={true},check: () -> Unit={}): ByteArray {
        var offset=0
        return readBackupDocumentBytes(permission,check,{ buffer ->
            if(offset==bytes.size) -1 else minOf(chunk,buffer.size,bytes.size-offset).also {count -> bytes.copyInto(buffer,0,offset,offset+count);offset+=count}
        },max)
    }
    @Test fun binaryChunksPreserveEveryByteIncludingSplitHeader() {
        val input=envelope()
        for(chunk in listOf(1,3,7,8,64,256)) assertContentEquals(input,read(input,chunk))
    }
    @Test fun exactLimitAcceptedAndOneExtraByteRejected() {
        assertEquals(256,read(envelope(256),max=256).size)
        assertFailsWith<BackupReadTooLarge> {read(envelope(257),max=256)}
    }
    @Test fun emptyTruncatedAndForeignHeadersAreRejected() {
        for(bytes in listOf(byteArrayOf(),envelope(112),ByteArray(129))) assertFailsWith<BackupReadInvalid> {read(bytes)}
    }
    @Test fun stalledOrInvalidProvidersDoNotSpin() {
        assertFailsWith<BackupReadInvalid> {readBackupDocumentBytes({true},{},{0},256)}
        assertFailsWith<BackupReadInvalid> {readBackupDocumentBytes({true},{},{it.size+1},256)}
    }
    @Test fun revokedPermissionAndCancellationStopReading() {
        var checks=0
        assertFailsWith<BackupReadRevoked> {read(envelope(),permission={++checks<4})}
        var cancellationChecks=0
        assertFailsWith<CancellationException> {read(envelope(),check={if(++cancellationChecks==4) throw CancellationException("Test cancellation", null)})}
    }
    @Test fun temporaryReadBufferIsClearedOnFailure() {
        var buffer: ByteArray?=null
        assertFailsWith<IllegalStateException> {
            readBackupDocumentBytes({true},{},{target ->buffer=target;target.fill(55);error("provider failure")},256)
        }
        assertTrue(assertNotNull(buffer).all {it==0.toByte()})
    }
    @Test fun providerInputIsNotModifiedByReturnedBufferCleanup() {
        val bytes=envelope();val original=bytes.copyOf();val result=read(bytes)
        result.fill(0);assertContentEquals(original,bytes)
    }
}

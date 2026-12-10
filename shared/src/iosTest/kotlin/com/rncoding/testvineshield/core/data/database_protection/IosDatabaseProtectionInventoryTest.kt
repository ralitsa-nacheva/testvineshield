@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.cinterop.*
import kotlinx.coroutines.runBlocking
import platform.Foundation.*
import platform.posix.*
import kotlin.test.*

class IosDatabaseProtectionInventoryTest {
    private var root = ""
    private val keys = object : DatabaseKeyRepository {
        override suspend fun load(): DatabaseKeyLoadResult = DatabaseKeyLoadResult.Missing
        override suspend fun createCandidate(): DatabaseKeyCreationResult = error("Must not create")
    }
    @BeforeTest fun setup() { root = NSTemporaryDirectory() + "p06c-tests-" + NSUUID().UUIDString }
    @AfterTest fun cleanup() { if (NSFileManager.defaultManager.fileExistsAtPath(root)) check(NSFileManager.defaultManager.removeItemAtPath(root, null)) }
    private fun repository() = DatabaseBootstrapInventoryRepositoryImpl(IosDatabaseProtectionFileProbe(root), keys)
    private fun write(name: String, bytes: ByteArray) {
        check(NSFileManager.defaultManager.createDirectoryAtPath(root, true, null, null))
        val file = checkNotNull(fopen("$root/$name", "wb"))
        try { if (bytes.isNotEmpty()) bytes.usePinned { check(fwrite(it.addressOf(0), 1.convert(), bytes.size.convert(), file).toLong() == bytes.size.toLong()) } }
        finally { fclose(file) }
    }
    @Test fun absentDirectoryIsObservedWithoutCreation(): Unit = runBlocking {
        val result = repository().inspect(); assertFalse(NSFileManager.defaultManager.fileExistsAtPath(root))
        assertEquals(DatabaseBootstrapDecision.RecordFreshIntent, DatabaseBootstrapPlanner.decide(result, true))
    }
    @Test fun boundedHeaderAndSidecarObservationDoesNotCreateAdditionalFiles(): Unit = runBlocking {
        write(DatabaseProtectionLayout.SOURCE, "SQLite format 3\u0000".encodeToByteArray() + ByteArray(100_000) { 5 })
        write("vineshield.db-wal", byteArrayOf(1, 2))
        assertEquals(16, IosDatabaseProtectionFileProbe(root).read(DatabaseProtectionLayout.SOURCE, 16).prefix.size)
        val result = repository().inspect(); assertEquals(DatabaseFileKind.PlaintextHeader, result.source.kind); assertEquals(setOf("-wal"), result.source.sidecars)
        assertEquals(setOf("vineshield.db", "vineshield.db-wal"), NSFileManager.defaultManager.contentsOfDirectoryAtPath(root, null)!!.toSet())
    }
    @Test fun alternateAndMalformedJournalArePreservedForRecovery(): Unit = runBlocking {
        write("vine_shield.db-journal", byteArrayOf(1)); write(DatabaseProtectionLayout.JOURNAL, "bad".encodeToByteArray())
        val result = repository().inspect(); assertEquals(ProtectionJournal.Invalid, result.journal)
        assertEquals(DatabaseBootstrapDecision.Recover(DatabaseRecoveryReason.AlternateDatabasePath), DatabaseBootstrapPlanner.decide(result, true))
        assertEquals(setOf("vine_shield.db-journal", DatabaseProtectionLayout.JOURNAL), NSFileManager.defaultManager.contentsOfDirectoryAtPath(root, null)!!.toSet())
    }
}

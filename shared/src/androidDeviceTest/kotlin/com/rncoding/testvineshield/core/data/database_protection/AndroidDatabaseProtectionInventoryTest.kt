package com.rncoding.testvineshield.core.data.database_protection

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class AndroidDatabaseProtectionInventoryTest {
    private lateinit var root: File
    private val keys = object : DatabaseKeyRepository {
        override suspend fun load(): DatabaseKeyLoadResult = DatabaseKeyLoadResult.Missing
        override suspend fun createCandidate(): DatabaseKeyCreationResult = error("Must not create")
    }
    @Before fun setup() { root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "p06c-tests-${UUID.randomUUID()}") }
    @After fun cleanup() { root.deleteRecursively() }
    private fun repository() = DatabaseBootstrapInventoryRepositoryImpl(AndroidDatabaseProtectionFileProbe(root), keys)
    @Test fun absentDirectoryStaysAbsent(): Unit = runBlocking {
        val inventory = repository().inspect(); assertFalse(root.exists())
        assertEquals(DatabaseBootstrapDecision.RecordFreshIntent, DatabaseBootstrapPlanner.decide(inventory, true))
    }
    @Test fun filesAndWalAreReadBoundedlyWithoutMutation(): Unit = runBlocking {
        check(root.mkdir()); val main = File(root, DatabaseProtectionLayout.SOURCE)
        val bytes = "SQLite format 3\u0000".encodeToByteArray() + ByteArray(100_000) { 5 }; main.writeBytes(bytes)
        val wal = File(root, "vineshield.db-wal"); wal.writeBytes(byteArrayOf(1, 2, 3))
        val probe = AndroidDatabaseProtectionFileProbe(root)
        assertEquals(16, probe.read(DatabaseProtectionLayout.SOURCE, 16).prefix.size)
        val result = repository().inspect(); assertEquals(DatabaseFileKind.PlaintextHeader, result.source.kind); assertEquals(setOf("-wal"), result.source.sidecars)
        assertContentEquals(bytes, main.readBytes()); assertContentEquals(byteArrayOf(1, 2, 3), wal.readBytes())
        assertEquals(setOf("vineshield.db", "vineshield.db-wal"), root.list()!!.toSet())
    }
    @Test fun alternateSidecarBlocksFreshInstall(): Unit = runBlocking {
        check(root.mkdir()); File(root, "vine_shield.db-journal").writeBytes(byteArrayOf())
        assertEquals(DatabaseBootstrapDecision.Recover(DatabaseRecoveryReason.AlternateDatabasePath), DatabaseBootstrapPlanner.decide(repository().inspect(), true))
    }
    @Test fun symbolicLinkIsNotFollowed(): Unit = runBlocking {
        check(root.mkdir()); val target = File(root, "target"); target.writeBytes("SQLite format 3\u0000".encodeToByteArray())
        Files.createSymbolicLink(File(root, DatabaseProtectionLayout.SOURCE).toPath(), target.toPath())
        assertEquals(DatabaseFileKind.Unavailable, repository().inspect().source.kind)
        assertContentEquals("SQLite format 3\u0000".encodeToByteArray(), target.readBytes())
    }
    @Test fun markerReadIsStrictAndNoCandidateIsCreated(): Unit = runBlocking {
        check(root.mkdir()); File(root, DatabaseProtectionLayout.JOURNAL).writeBytes(ProtectionJournalCodec.encode(ProtectionJournal.Record(ProtectionSource.Fresh, ProtectionPhase.Preparing)))
        val result = repository().inspect()
        assertEquals(DatabaseBootstrapDecision.PrepareKeyForRecordedIntent, DatabaseBootstrapPlanner.decide(result, true))
        assertEquals(setOf(DatabaseProtectionLayout.JOURNAL), root.list()!!.toSet())
    }
}

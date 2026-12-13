package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.*
import kotlin.test.*

class DatabaseProtectionJournalTest {
    private val first = ProtectionJournal.Record(ProtectionSource.Plaintext, ProtectionPhase.Preparing)
    private val second = first.copy(phase = ProtectionPhase.Copying)
    private class Files : ProtectionJournalFiles {
        var current: ByteArray? = null; var staged: ByteArray? = null
        var fault: String? = null; var writes = 0; var syncs = 0
        private fun trip(point: String) { if (fault == point) error("Injected journal failure") }
        override fun readStaged():ByteArray?=staged
        override fun hasStaged(): Boolean { trip("inspect"); return staged != null }
        override fun readCurrent(): ByteArray? = current?.copyOf()
        override fun writeStaged(bytes: ByteArray) {
            writes++; trip("before-stage"); check(staged == null); staged = bytes.copyOf(); trip("after-stage")
        }
        override fun replaceWithStaged() { trip("before-rename"); current = staged; staged = null; trip("after-rename") }
        override fun confirmDurable() { syncs++; trip("sync") }
    }
    @Test fun initialIntentIsConfirmedOnlyAfterReadbackAndSync() {
        val f = Files(); assertEquals(JournalCommit.Confirmed, DatabaseProtectionJournalStore(f).transition(null, first))
        assertEquals(first, ProtectionJournalCodec.decode(f.current!!)); assertEquals(1, f.syncs); assertNull(f.staged)
    }
    @Test fun transitionsCannotSkipReverseOrChangeSource() {
        val f = Files().apply { current = ProtectionJournalCodec.encode(first) }; val store = DatabaseProtectionJournalStore(f)
        for (next in listOf(first, first.copy(phase = ProtectionPhase.Verified), second.copy(source = ProtectionSource.Fresh))) assertEquals(JournalCommit.Conflict, store.transition(first, next))
        assertEquals(JournalCommit.Conflict, store.transition(null, second)); assertEquals(0, f.writes)
    }
    @Test fun staleExpectedStateDoesNotWrite() {
        val f = Files().apply { current = ProtectionJournalCodec.encode(second.copy(phase = ProtectionPhase.Active)) }
        assertEquals(JournalCommit.Conflict, DatabaseProtectionJournalStore(f).transition(first, second)); assertEquals(0, f.writes)
    }
    @Test fun retryAfterSuccessfulRenameOnlyReconfirmsDurability() {
        val f = Files().apply { current = ProtectionJournalCodec.encode(second) }
        assertEquals(JournalCommit.Confirmed, DatabaseProtectionJournalStore(f).transition(first, second)); assertEquals(0, f.writes); assertEquals(1, f.syncs)
    }
    @Test fun corruptCurrentIsPreserved() {
        val f = Files().apply { current = byteArrayOf(1, 2) }
        assertEquals(JournalCommit.Unavailable, DatabaseProtectionJournalStore(f).transition(first, second)); assertContentEquals(byteArrayOf(1, 2), f.current); assertEquals(0, f.writes)
    }
    @Test fun conflictingStagedRemnantIsPreservedWithoutPromotion() {
        val f = Files().apply { current = ProtectionJournalCodec.encode(first); staged = ProtectionJournalCodec.encode(first.copy(phase = ProtectionPhase.Verified)) }
        assertEquals(JournalCommit.Uncertain, DatabaseProtectionJournalStore(f).transition(first, second)); assertEquals(first, ProtectionJournalCodec.decode(f.current!!)); assertNotNull(f.staged); assertEquals(0, f.writes)
    }
    @Test fun eachWriteFailurePreservesOldOrNewRecordWithoutCleanup() {
        for (point in listOf("before-stage", "after-stage", "before-rename", "after-rename", "sync")) {
            val f = Files().apply { current = ProtectionJournalCodec.encode(first); fault = point }
            assertEquals(JournalCommit.Uncertain, DatabaseProtectionJournalStore(f).transition(first, second), point)
            assertTrue(ProtectionJournalCodec.decode(f.current!!) in listOf(first, second))
            if (point in listOf("after-stage", "before-rename")) assertNotNull(f.staged)
        }
    }
    @Test fun failedReadIsNotMissing() {
        val f = Files().apply { fault = "inspect" }
        assertEquals(JournalCommit.Unavailable, DatabaseProtectionJournalStore(f).transition(null, first)); assertEquals(0, f.writes)
    }
    @Test fun syncFailureCannotReturnConfirmedButRetryCanConfirm() {
        val f = Files().apply { current = ProtectionJournalCodec.encode(first); fault = "sync" }; val store = DatabaseProtectionJournalStore(f)
        assertEquals(JournalCommit.Uncertain, store.transition(first, second)); f.fault = null
        assertEquals(JournalCommit.Confirmed, store.transition(first, second)); assertEquals(1, f.writes)
    }
    @Test fun escapedSessionCannotWrite() {
        val f = Files(); val store = DatabaseProtectionJournalStore(f); store.closeSession()
        assertEquals(JournalCommit.Unavailable, store.transition(null, first)); assertEquals(0, f.writes)
    }
    @Test fun fullOrderedPhaseChainKeepsSourceIdentity() {
        for (source in ProtectionSource.entries) {
            val f = Files(); val store = DatabaseProtectionJournalStore(f); var previous: ProtectionJournal.Record? = null
            for (phase in ProtectionPhase.entries) {
                val next = ProtectionJournal.Record(source, phase); assertEquals(JournalCommit.Confirmed, store.transition(previous, next)); previous = next
            }
        }
    }
    @Test fun cancellationPreservesStagedRecord(): Unit = runBlocking {
        val f = Files(); val port = object : ProtectionJournalFiles by f {
            override fun writeStaged(bytes: ByteArray) { f.writeStaged(bytes); throw CancellationException("after stage", null) }
        }
        assertFailsWith<CancellationException> { DatabaseProtectionJournalStore(port).transition(null, first) }; assertNotNull(f.staged); assertNull(f.current)
    }
    @Test fun gateWaitsForWholeDatabaseSessionAndReleasesOnFailure(): Unit = runBlocking {
        val gate = DatabaseProtectionGate(); val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); var protected = false
        val database = async { gate.withDatabaseSession { entered.complete(Unit); release.await() } }
        entered.await(); val protection = async { gate.withProtectionSession { protected = true } }; yield(); assertFalse(protected)
        release.complete(Unit); database.await(); withTimeout(5_000) { protection.await() }; assertTrue(protected)
        assertFailsWith<IllegalStateException> { gate.withProtectionSession { error("injected") } }
        withTimeout(5_000) { gate.withDatabaseSession { } }
    }
    @Test fun cancelledGateWaiterDoesNotPoisonNextSession(): Unit = runBlocking {
        val gate = DatabaseProtectionGate(); val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val held = launch { gate.withDatabaseSession { entered.complete(Unit); release.await() } }; entered.await()
        val waiting = launch { gate.withProtectionSession { error("cancelled waiter entered") } }; yield(); waiting.cancelAndJoin()
        release.complete(Unit); held.join(); withTimeout(5_000) { gate.withProtectionSession { } }
    }
    @Test fun inventoryFlagsStagedAndHiddenProviderRemnants(): Unit = runBlocking {
        val files = object : DatabaseProtectionFileProbe {
            override fun list() = DirectoryProbeResult(setOf(DatabaseProtectionLayout.STAGED, ".vineshield.protected.v1.db.sealite-crash"))
            override fun read(name: String, limit: Int) = if (name == DatabaseProtectionLayout.STAGED) FileProbeResult(ProbeKind.Regular) else FileProbeResult(ProbeKind.Missing)
        }
        val keys = object : DatabaseKeyRepository {
            override suspend fun load(): DatabaseKeyLoadResult = DatabaseKeyLoadResult.Missing
            override suspend fun createCandidate(): DatabaseKeyCreationResult = error("must not create")
        }
        val state = DatabaseBootstrapInventoryRepositoryImpl(files, keys).inspect()
        assertEquals(ProtectionJournal.Invalid, state.journal); assertEquals(setOf(".vineshield.protected.v1.db.sealite-crash"), state.unrecognizedFiles)
    }
}

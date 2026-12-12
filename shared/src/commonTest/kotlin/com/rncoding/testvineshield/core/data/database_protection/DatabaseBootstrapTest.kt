package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class DatabaseBootstrapTest {
    private val absent = DatabaseFileState(DatabaseFileKind.Missing)
    private val plain = DatabaseFileState(DatabaseFileKind.PlaintextHeader)
    private val opaque = DatabaseFileState(DatabaseFileKind.Opaque)
    private fun state(source: DatabaseFileState = absent, candidate: DatabaseFileState = absent,
        key: DatabaseKeyPresence = DatabaseKeyPresence.Missing, journal: ProtectionJournal = ProtectionJournal.Missing) =
        DatabaseBootstrapInventory(source, candidate, absent, key, journal)
    private fun recorded(phase: ProtectionPhase, source: ProtectionSource = ProtectionSource.Plaintext) = ProtectionJournal.Record(source, phase)
    private fun plan(s: DatabaseBootstrapInventory) = DatabaseBootstrapPlanner.decide(s, writersQuiesced = true)
    private fun reject(s: DatabaseBootstrapInventory, reason: DatabaseRecoveryReason) = assertEquals(DatabaseBootstrapDecision.Recover(reason), plan(s))

    @Test fun writerQuiescenceIsRequiredByDefault() { assertEquals(DatabaseBootstrapDecision.QuiesceWriters, DatabaseBootstrapPlanner.decide(state())) }
    @Test fun genuinelyEmptyInstallationCanRecordFreshIntent() { assertEquals(DatabaseBootstrapDecision.RecordFreshIntent, plan(state())) }
    @Test fun plaintextWithWalRequiresSQLiteValidationBeforeIntent() {
        assertEquals(DatabaseBootstrapDecision.ValidatePlaintextThenRecordIntent, plan(state(plain.copy(sidecars = setOf("-wal", "-shm")))))
    }
    @Test fun zeroByteOrUnrecognizedSourceNeverMeansNewInstall() {
        reject(state(DatabaseFileState(DatabaseFileKind.Empty)), DatabaseRecoveryReason.EmptySource)
        reject(state(opaque), DatabaseRecoveryReason.UnknownSourceFormat)
    }
    @Test fun orphanSourceSidecarsPreserved() { for (suffix in DatabaseProtectionLayout.suffixes) reject(state(absent.copy(sidecars = setOf(suffix))), DatabaseRecoveryReason.OrphanSourceSidecars) }
    @Test fun alternateMainOrSidecarBlocksAllAutomaticPaths() {
        for (alternate in listOf(plain, absent.copy(sidecars = setOf("-wal")), DatabaseFileState(DatabaseFileKind.Empty)))
            reject(state().copy(alternate = alternate), DatabaseRecoveryReason.AlternateDatabasePath)
    }
    @Test fun unknownFilesAndUnavailableStorageFailClosed() {
        reject(state().copy(unrecognizedFiles = setOf("vineshield.db-copy")), DatabaseRecoveryReason.UnrecognizedFiles)
        reject(state().copy(storageUnavailable = true), DatabaseRecoveryReason.StorageUnavailable)
    }
    @Test fun untrackedKeyNeverCreatesOrOverwrites() {
        for (source in listOf(absent, plain)) reject(state(source, key = DatabaseKeyPresence.Available), DatabaseRecoveryReason.OrphanKey)
    }
    @Test fun untrackedCandidateIsNeverAdoptedOrDeleted() {
        for (candidate in listOf(opaque, plain, DatabaseFileState(DatabaseFileKind.Empty), absent.copy(sidecars = setOf("-journal"))))
            reject(state(plain, candidate, DatabaseKeyPresence.Available), DatabaseRecoveryReason.UntrackedCandidate)
    }
    @Test fun invalidMarkerIsNeverIgnored() { reject(state(journal = ProtectionJournal.Invalid), DatabaseRecoveryReason.InvalidJournal) }
    @Test fun preparingIntentAllowsKeyPreparationOnlyWithoutCandidate() {
        assertEquals(DatabaseBootstrapDecision.PrepareKeyForRecordedIntent, plan(state(plain, journal = recorded(ProtectionPhase.Preparing))))
        reject(state(plain, opaque, journal = recorded(ProtectionPhase.Preparing)), DatabaseRecoveryReason.MissingKey)
    }
    @Test fun confirmedKeyAndIntentCanBuildCandidateForEitherSource() {
        for (source in ProtectionSource.entries) assertEquals(DatabaseBootstrapDecision.BuildCandidate(source), plan(state(
            if (source == ProtectionSource.Plaintext) plain else absent, key = DatabaseKeyPresence.Available, journal = recorded(ProtectionPhase.Preparing, source))))
    }
    @Test fun interruptedPartialCandidateIsInspectedWithoutReset() {
        for (candidate in listOf(DatabaseFileState(DatabaseFileKind.Empty), absent.copy(sidecars = setOf("-wal"))))
            assertEquals(DatabaseBootstrapDecision.InspectIncompleteCandidate, plan(state(plain, candidate, DatabaseKeyPresence.Available, recorded(ProtectionPhase.Copying))))
    }
    @Test fun opaqueCandidateAlwaysRequiresNativeVerification() {
        for (phase in listOf(ProtectionPhase.Preparing, ProtectionPhase.Copying, ProtectionPhase.Verified))
            assertEquals(DatabaseBootstrapDecision.VerifyCandidate(phase), plan(state(plain, opaque, DatabaseKeyPresence.Available, recorded(phase))))
    }
    @Test fun activeMissingKeyNeverFallsBackToPlaintextSource() {
        for (phase in listOf(ProtectionPhase.Active, ProtectionPhase.Cleaned))
            reject(state(if (phase == ProtectionPhase.Active) plain else absent, opaque, journal = recorded(phase)), DatabaseRecoveryReason.MissingKey)
    }
    @Test fun activeCandidateNeedsKeyedVerificationAndReportsPlaintextCleanup() {
        assertEquals(DatabaseBootstrapDecision.VerifyActive(true), plan(state(plain, opaque, DatabaseKeyPresence.Available, recorded(ProtectionPhase.Active))))
        assertEquals(DatabaseBootstrapDecision.VerifyActive(false), plan(state(absent, opaque, DatabaseKeyPresence.Available, recorded(ProtectionPhase.Active))))
    }
    @Test fun cleanedStateRejectsPlaintextReappearance() {
        reject(state(plain, opaque, DatabaseKeyPresence.Available, recorded(ProtectionPhase.Cleaned)), DatabaseRecoveryReason.CleanupStateMismatch)
        assertEquals(DatabaseBootstrapDecision.VerifyActive(false), plan(state(absent, opaque, DatabaseKeyPresence.Available, recorded(ProtectionPhase.Cleaned))))
    }
    @Test fun recordedCopyCannotStartOverWhenCandidateMissing() {
        for (phase in listOf(ProtectionPhase.Copying, ProtectionPhase.Verified, ProtectionPhase.Active))
            reject(state(plain, key = DatabaseKeyPresence.Available, journal = recorded(phase)), DatabaseRecoveryReason.MissingCandidate)
    }
    @Test fun recordedPlaintextSourceLossBlocksPrepublication() {
        for (phase in listOf(ProtectionPhase.Preparing, ProtectionPhase.Copying, ProtectionPhase.Verified))
            reject(state(absent, opaque, DatabaseKeyPresence.Available, recorded(phase)), DatabaseRecoveryReason.SourceMismatch)
    }
    @Test fun freshIntentCannotHideAnExistingDatabase() {
        reject(state(plain, opaque, DatabaseKeyPresence.Available, recorded(ProtectionPhase.Preparing, ProtectionSource.Fresh)), DatabaseRecoveryReason.SourceMismatch)
    }
    @Test fun plaintextCandidateNeverBecomesProtected() {
        for (phase in ProtectionPhase.entries) reject(state(if (phase == ProtectionPhase.Cleaned) absent else plain, plain, DatabaseKeyPresence.Available, recorded(phase)), DatabaseRecoveryReason.PlaintextCandidate)
    }
    @Test fun unreadableFilesAndKeysNeverReturnReady() {
        reject(state(plain, key = DatabaseKeyPresence.Unavailable), DatabaseRecoveryReason.KeyUnavailable)
        reject(state(candidate = DatabaseFileState(DatabaseFileKind.Unavailable)), DatabaseRecoveryReason.StorageUnavailable)
    }
    @Test fun journalCodecRejectsUnknownDuplicateTruncatedOrExtendedRecords() {
        for (source in ProtectionSource.entries) for (phase in ProtectionPhase.entries) {
            val record = recorded(phase, source); assertEquals(record, ProtectionJournalCodec.decode(ProtectionJournalCodec.encode(record)))
        }
        for (text in listOf("", "VSP2\nsource=Fresh\nphase=Preparing\n", "VSP1\nsource=Fresh\nphase=Preparing", "VSP1\nsource=Fresh\nphase=Future\n", "VSP1\nsource=Fresh\nphase=Preparing\nextra=1\n", "a".repeat(97), "VSP1\r\nsource=Fresh\r\nphase=Preparing\r\n"))
            assertEquals(ProtectionJournal.Invalid, ProtectionJournalCodec.decode(text.encodeToByteArray()))
    }

    private class Files : DatabaseProtectionFileProbe {
        val data = mutableMapOf<String, ByteArray>(); var unavailable: String? = null; var listCalls = 0; var changed = false
        override fun list(): DirectoryProbeResult {
            listCalls++; return DirectoryProbeResult(data.keys.toSet() + if (changed && listCalls > 1) setOf("vineshield.db-wal") else emptySet())
        }
        override fun read(name: String, limit: Int): FileProbeResult {
            assertTrue(name in DatabaseProtectionLayout.names); assertTrue(limit <= 97)
            if (name == unavailable) return FileProbeResult(ProbeKind.Unavailable)
            val bytes = data[name] ?: return FileProbeResult(ProbeKind.Missing)
            return FileProbeResult(ProbeKind.Regular, bytes.size.toLong(), bytes.copyOf(minOf(limit, bytes.size)))
        }
    }
    private class Keys(var result: DatabaseKeyLoadResult = DatabaseKeyLoadResult.Missing) : DatabaseKeyRepository {
        var creates = 0; var failure: Exception? = null
        override suspend fun load(): DatabaseKeyLoadResult { failure?.let { throw it }; return result }
        override suspend fun createCandidate(): DatabaseKeyCreationResult { creates++; error("Inventory must not create keys") }
    }
    @Test fun inventoryUsesFixedNamesAndClosesLoadedKeyWithoutCreating(): Unit = runBlocking {
        val owned = OwnedDatabaseKey(ByteArray(32) { (it + 1).toByte() }); val keys = Keys(DatabaseKeyLoadResult.Available(owned))
        val files = Files().apply { data[DatabaseProtectionLayout.SOURCE] = "SQLite format 3\u0000more".encodeToByteArray(); data["vineshield.db-wal"] = byteArrayOf(1) }
        val inventory = DatabaseBootstrapInventoryRepositoryImpl(files, keys).inspect()
        assertEquals(DatabaseFileKind.PlaintextHeader, inventory.source.kind); assertEquals(setOf("-wal"), inventory.source.sidecars)
        assertEquals(DatabaseKeyPresence.Available, inventory.key); assertEquals(0, keys.creates)
        assertFailsWith<IllegalStateException> { owned.withBytes { } }
    }
    @Test fun inventoryDoesNotLabelOpaqueOrShortBytesAsEncrypted(): Unit = runBlocking {
        for (bytes in listOf(byteArrayOf(1), ByteArray(100) { 7 })) {
            val files = Files().apply { data[DatabaseProtectionLayout.SOURCE] = bytes }
            assertEquals(DatabaseFileKind.Opaque, DatabaseBootstrapInventoryRepositoryImpl(files, Keys()).inspect().source.kind)
        }
    }
    @Test fun inventoryDetectsNamesChangingDuringObservation(): Unit = runBlocking {
        val files = Files().apply { changed = true }
        assertTrue(DatabaseBootstrapInventoryRepositoryImpl(files, Keys()).inspect().storageUnavailable)
    }
    @Test fun inventoryRejectsUnreadableSidecarAndMalformedMarker(): Unit = runBlocking {
        val files = Files().apply { unavailable = "vineshield.db-shm"; data[DatabaseProtectionLayout.JOURNAL] = "bad".encodeToByteArray() }
        val result = DatabaseBootstrapInventoryRepositoryImpl(files, Keys()).inspect()
        assertEquals(DatabaseFileKind.Unavailable, result.source.kind); assertEquals(ProtectionJournal.Invalid, result.journal)
    }
    @Test fun inventoryPropagatesCancellationAndDoesNotGenerate(): Unit = runBlocking {
        val keys = Keys().apply { failure = CancellationException("injected", null) }
        assertFailsWith<CancellationException> { DatabaseBootstrapInventoryRepositoryImpl(Files(), keys).inspect() }; assertEquals(0, keys.creates)
    }

    @Test fun exactEmptyRoomLockFilesAreRecognizedWithoutCreatingKeys(): Unit = runBlocking {
        val expected = (listOf(DatabaseProtectionLayout.SOURCE, DatabaseProtectionLayout.CANDIDATE) + DatabaseProtectionLayout.REFERENCES).map { "$it.lck" }.toSet()
        assertEquals(expected, DatabaseProtectionLayout.ROOM_LOCKS.toSet())
        val files = Files().apply { expected.forEach { data[it] = byteArrayOf() } }
        val keys = Keys()
        val inventory = DatabaseBootstrapInventoryRepositoryImpl(files, keys).inspect()
        assertTrue(inventory.unrecognizedFiles.isEmpty()); assertFalse(inventory.storageUnavailable)
        assertEquals(DatabaseBootstrapDecision.RecordFreshIntent, plan(inventory)); assertEquals(0, keys.creates)
    }
    @Test fun nonemptyRoomLockFilesStopBeforeIntent(): Unit = runBlocking {
        for (name in DatabaseProtectionLayout.ROOM_LOCKS) {
            val files = Files().apply { data[name] = byteArrayOf(1) }
            reject(DatabaseBootstrapInventoryRepositoryImpl(files, Keys()).inspect(), DatabaseRecoveryReason.StorageUnavailable)
            assertContentEquals(byteArrayOf(1), files.data[name])
        }
    }
    @Test fun unreadableOrNonregularRoomLocksStopBeforeIntent(): Unit = runBlocking {
        for (name in DatabaseProtectionLayout.ROOM_LOCKS) {
            val files = Files().apply { unavailable = name }
            reject(DatabaseBootstrapInventoryRepositoryImpl(files, Keys()).inspect(), DatabaseRecoveryReason.StorageUnavailable)
        }
    }
    @Test fun arbitraryAndAlternateRoomLikeLockNamesRemainUnrecognized(): Unit = runBlocking {
        for (name in listOf("vineshield.unknown.db.lck", "vineshield.db.lck.bak", "VINESHIELD.db.lck", "vine_shield.db.lck")) {
            val files = Files().apply { data[name] = byteArrayOf() }
            val inventory = DatabaseBootstrapInventoryRepositoryImpl(files, Keys()).inspect()
            assertEquals(setOf(name), inventory.unrecognizedFiles)
            reject(inventory, DatabaseRecoveryReason.UnrecognizedFiles)
        }
    }
    @Test fun roomLocksDoNotHideOrphanWalFiles(): Unit = runBlocking {
        val files = Files().apply {
            data[DatabaseProtectionLayout.SOURCE + ".lck"] = byteArrayOf()
            data[DatabaseProtectionLayout.SOURCE + "-wal"] = byteArrayOf(1)
        }
        reject(DatabaseBootstrapInventoryRepositoryImpl(files, Keys()).inspect(), DatabaseRecoveryReason.OrphanSourceSidecars)
    }
}

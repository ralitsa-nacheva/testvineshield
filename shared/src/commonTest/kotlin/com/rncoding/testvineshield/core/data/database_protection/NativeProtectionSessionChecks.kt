package com.rncoding.testvineshield.core.data.database_protection

import androidx.room.useReaderConnection
import androidx.room.RoomDatabase
import com.rncoding.testvineshield.core.data.local.database.scopedProtectedRoom
import com.rncoding.testvineshield.core.data.local.database.createProtectedVineshieldDatabaseProvider
import com.rncoding.testvineshield.core.domain.startup.DatabaseStartupFailure
import com.rncoding.testvineshield.core.domain.startup.DatabaseStartupIssue
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlin.test.*

/** No @Test methods: called only from native wrappers with isolated roots and synthetic keys. */
internal class NativeProtectionSessionChecks(
    private val storage:ProtectionBackendStorage,
    private val builder:(String)->RoomDatabase.Builder<VineshieldDatabase>,
    private val writeStaged:(ProtectionJournal.Record?,ProtectionJournal.Record)->Unit={ _,_->error("Staged fixture not supplied") },
    private val access:(DatabaseKeyRepository)->DatabaseProtectionExclusiveAccess
) {
    private class Keys:DatabaseKeyRepository {
        var created=0
        private var exists=false
        override suspend fun load():DatabaseKeyLoadResult =
            if(exists) DatabaseKeyLoadResult.Available(OwnedDatabaseKey(ByteArray(32){7})) else DatabaseKeyLoadResult.Missing
        override suspend fun createCandidate():DatabaseKeyCreationResult {
            if(exists) return DatabaseKeyCreationResult.AlreadyExists
            exists=true;created++;return DatabaseKeyCreationResult.Created(OwnedDatabaseKey(ByteArray(32){7}))
        }
    }
    private suspend fun seed(legacy:Boolean=false)=SealiteProtectionBackendChecks(storage,builder).seedSource(legacy)
    private suspend fun run(keys:Keys)=DatabaseProtectionCoordinator(access(keys)).run()
    suspend fun currentSourceCompletesCoordinator() {
        seed();val keys=Keys()
        assertEquals(DatabaseProtectionOutcome.VerifiedActive(true),run(keys));assertEquals(1,keys.created)
        assertEquals(ProbeKind.Regular,storage.probe.read(DatabaseProtectionLayout.SOURCE,0).kind)
    }
    suspend fun fourteenSourceCompletesCoordinatorWithoutUpgradingOriginal() {
        seed(true);val keys=Keys()
        assertEquals(DatabaseProtectionOutcome.VerifiedActive(true),run(keys));assertEquals(1,keys.created)
        BundledSQLiteDriver().open(storage.path(ProtectionDatabaseFile.Source),1).use { c ->
            c.prepare("PRAGMA user_version").use { assertTrue(it.step());assertEquals(14L,it.getLong(0)) }
        }
    }
    suspend fun freshSourceCompletesCoordinator() {
        val keys=Keys();assertEquals(DatabaseProtectionOutcome.VerifiedActive(true),run(keys));assertEquals(1,keys.created)
        assertFalse(storage.hasFootprint(ProtectionDatabaseFile.Source))
    }
    suspend fun schemaDriftStopsBeforeIntentAndKey() {
        seed()
        BundledSQLiteDriver().open(storage.path(ProtectionDatabaseFile.Source)).use { it.execSQL("ALTER TABLE user ADD COLUMN unreviewed TEXT") }
        val keys=Keys();assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.InvalidCopy),run(keys))
        assertEquals(0,keys.created);assertEquals(ProbeKind.Missing,storage.probe.read(DatabaseProtectionLayout.JOURNAL,0).kind)
        assertFalse(storage.hasFootprint(ProtectionDatabaseFile.Candidate))
    }
    suspend fun unsupportedVersionStopsBeforeIntentAndKey() {
        seed()
        BundledSQLiteDriver().open(storage.path(ProtectionDatabaseFile.Source)).use { it.execSQL("PRAGMA user_version=13") }
        val keys=Keys();assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.InvalidCopy),run(keys));assertEquals(0,keys.created)
        assertEquals(ProbeKind.Missing,storage.probe.read(DatabaseProtectionLayout.JOURNAL,0).kind)
    }
    suspend fun escapedSessionAndKeyProxyExpire() {
        val keys=Keys();val expired=access(keys).withSession { it }
        assertFailsWith<IllegalStateException> { expired.keys.load() }
        assertFailsWith<IllegalStateException> { expired.keys.createCandidate() }
        assertFailsWith<IllegalStateException> { expired.inspect() }
        assertEquals(0,keys.created)
    }

    suspend fun protectedPoolStaysUsableUntilScopeEnds() {
        seed();val keys=Keys()
        val lifecycle=scopedProtectedRoom(access(keys),storage.path(ProtectionDatabaseFile.Candidate),builder)
        val expired=lifecycle.withDatabase { handle ->
            val database=handle.requireOpen().database
            repeat(2) {
                database.useReaderConnection { c -> c.usePrepared("SELECT count(*) FROM user") {
                    assertTrue(it.step());assertEquals(2L,it.getLong(0))
                } }
            }
            handle
        }
        assertFailsWith<IllegalStateException> { expired.requireOpen() }
        assertEquals(1,keys.created)
        assertEquals(ProbeKind.Missing,storage.probe.read(DatabaseProtectionLayout.SOURCE,0).kind)
    }
    suspend fun freshProtectedPoolCanWriteWithoutPlaintextOriginal() {
        val keys=Keys()
        val lifecycle=scopedProtectedRoom(access(keys),storage.path(ProtectionDatabaseFile.Candidate),builder)
        lifecycle.withDatabase { handle ->
            handle.requireOpen().database.userDao().insertUser(
                com.rncoding.testvineshield.core.data.local.database.entities.UserEntity(
                    email="scoped@example.invalid",passwordHash="HASH",passwordSalt="SALT"))
        }
        // Reopening an Active journal verifies current protected state, not the old empty reference.
        lifecycle.withDatabase { handle ->
            handle.requireOpen().database.useReaderConnection { c -> c.usePrepared("SELECT count(*) FROM user") {
                assertTrue(it.step());assertEquals(1L,it.getLong(0))
            } }
        }
        assertFalse(storage.hasFootprint(ProtectionDatabaseFile.Source));assertEquals(1,keys.created)
    }

    suspend fun startupOwnerPublishesOneProtectedPool() {
        seed();val keys=Keys()
        val provider=createProtectedVineshieldDatabaseProvider(scopedProtectedRoom(access(keys),storage.path(ProtectionDatabaseFile.Candidate),builder))
        try {
            assertFailsWith<IllegalStateException> { provider.requireReady() }
            coroutineScope { val a=async { provider.initialize() };val b=async { provider.initialize() };a.await();b.await() }
            val database=provider.requireReady();provider.initialize();assertSame(database,provider.requireReady())
            database.useReaderConnection { c -> c.usePrepared("SELECT count(*) FROM user") {
                assertTrue(it.step());assertEquals(2L,it.getLong(0))
            } }
            assertEquals(1,keys.created)
        } finally { provider.closeAndJoin() }
        assertFailsWith<IllegalStateException> { provider.requireReady() }
    }
    suspend fun startupOwnerFreshInstallationReopensWithoutNewKey() {
        val keys=Keys()
        suspend fun start() {
            val provider=createProtectedVineshieldDatabaseProvider(scopedProtectedRoom(access(keys),storage.path(ProtectionDatabaseFile.Candidate),builder))
            try { provider.initialize();provider.requireReady() } finally { provider.closeAndJoin() }
        }
        start();start();assertEquals(1,keys.created)
        assertFalse(storage.hasFootprint(ProtectionDatabaseFile.Source))
    }

    suspend fun startupSchemaDriftReportsSafeRecovery() {
        seed()
        BundledSQLiteDriver().open(storage.path(ProtectionDatabaseFile.Source)).use { it.execSQL("ALTER TABLE user ADD COLUMN unreviewed TEXT") }
        val keys=Keys()
        val provider=createProtectedVineshieldDatabaseProvider(scopedProtectedRoom(access(keys),storage.path(ProtectionDatabaseFile.Candidate),builder))
        try {
            val failure=assertFailsWith<DatabaseStartupFailure> { provider.initialize() }
            assertEquals(DatabaseStartupIssue.Verification,failure.issue)
            assertEquals(0,keys.created)
            assertEquals(ProbeKind.Missing,storage.probe.read(DatabaseProtectionLayout.JOURNAL,0).kind)
            assertFalse(storage.hasFootprint(ProtectionDatabaseFile.Candidate))
        } finally { provider.closeAndJoin() }
    }

    suspend fun stagedInitialIntentResumesAfterSourceValidation() {
        seed();val keys=Keys()
        writeStaged(null,ProtectionJournal.Record(ProtectionSource.Plaintext,ProtectionPhase.Preparing))
        assertEquals(DatabaseProtectionOutcome.VerifiedActive(true),run(keys));assertEquals(1,keys.created)
        assertEquals(ProbeKind.Missing,storage.probe.read(DatabaseProtectionLayout.STAGED,0).kind)
    }
    suspend fun stagedCopyingResumesWithoutRegeneratingKey() {
        seed(true);val keys=Keys()
        val created=keys.createCandidate() as DatabaseKeyCreationResult.Created
        created.key.use { SealiteProtectionBackend(storage,com.rncoding.testvineshield.core.data.local.database.roomProtectionAccess(builder)).buildCandidate(ProtectionSource.Plaintext,it) }
        val current=ProtectionJournal.Record(ProtectionSource.Plaintext,ProtectionPhase.Preparing)
        writeStaged(current,current.copy(phase=ProtectionPhase.Copying))
        assertEquals(DatabaseProtectionOutcome.VerifiedActive(true),run(keys));assertEquals(1,keys.created)
    }
    suspend fun stagedActiveNeverBypassesChangedDataProof() {
        seed();val keys=Keys()
        val created=keys.createCandidate() as DatabaseKeyCreationResult.Created
        created.key.use { key ->
            SealiteProtectionBackend(storage,com.rncoding.testvineshield.core.data.local.database.roomProtectionAccess(builder)).buildCandidate(ProtectionSource.Plaintext,key)
            key.withBytes { io.github.pasichdev.sealite.SealiteKey.raw(it) }.use { secret ->
                io.github.pasichdev.sealite.SealiteDriver(secret).use { driver ->
                    driver.open(storage.path(ProtectionDatabaseFile.Candidate)).use { it.execSQL("UPDATE user SET pass_hash='changed'") }
                }
            }
        }
        val current=ProtectionJournal.Record(ProtectionSource.Plaintext,ProtectionPhase.Verified)
        val next=current.copy(phase=ProtectionPhase.Active);writeStaged(current,next)
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.MigrationNotVerified),run(keys))
        assertContentEquals(ProtectionJournalCodec.encode(current),storage.probe.read(DatabaseProtectionLayout.JOURNAL,97).prefix)
        assertContentEquals(ProtectionJournalCodec.encode(next),storage.probe.read(DatabaseProtectionLayout.STAGED,97).prefix)
        assertEquals(1,keys.created)
    }

    private suspend fun cleanupWith(keys:Keys,value:Byte=7)=access(keys).withSession { session ->
        OwnedDatabaseKey(ByteArray(32){value}).use { session.cleanupVerified(it) }
    }
    suspend fun verifiedCleanupRecordsCleanedAndIsIdempotent() {
        seed();val keys=Keys();assertEquals(DatabaseProtectionOutcome.VerifiedActive(true),run(keys))
        assertTrue(cleanupWith(keys));assertTrue(obsoleteFilesAbsent(storage.probe))
        val record=ProtectionJournalCodec.decode(storage.probe.read(DatabaseProtectionLayout.JOURNAL,97).prefix) as ProtectionJournal.Record
        assertEquals(ProtectionPhase.Cleaned,record.phase);assertTrue(cleanupWith(keys));assertEquals(1,keys.created)
    }
    suspend fun wrongKeyCannotDeleteObsoleteCopies() {
        seed();val keys=Keys();assertEquals(DatabaseProtectionOutcome.VerifiedActive(true),run(keys))
        assertFalse(cleanupWith(keys,9))
        assertEquals(ProbeKind.Regular,storage.probe.read(DatabaseProtectionLayout.SOURCE,0).kind)
        assertTrue(storage.hasFootprint(ProtectionDatabaseFile.Reference))
    }
    suspend fun newProtectedWritesSurviveCleanup() {
        seed();val keys=Keys();assertEquals(DatabaseProtectionOutcome.VerifiedActive(true),run(keys))
        OwnedDatabaseKey(ByteArray(32){7}).use { key -> key.withBytes { io.github.pasichdev.sealite.SealiteKey.raw(it) }.use { secret ->
            io.github.pasichdev.sealite.SealiteDriver(secret).use { driver ->
                driver.open(storage.path(ProtectionDatabaseFile.Candidate)).use { it.execSQL("UPDATE user SET pass_hash='AFTER_ACTIVE'") }
            }
        } }
        assertTrue(cleanupWith(keys))
        OwnedDatabaseKey(ByteArray(32){7}).use { key -> key.withBytes { io.github.pasichdev.sealite.SealiteKey.raw(it) }.use { secret ->
            io.github.pasichdev.sealite.SealiteDriver(secret).use { driver ->
                driver.open(storage.path(ProtectionDatabaseFile.Candidate),1).use { c -> c.prepare("SELECT pass_hash FROM user").use {
                    var count=0;while(it.step()) { assertEquals("AFTER_ACTIVE",it.getText(0));count++ };assertEquals(2,count)
                } }
            }
        } }
        assertTrue(obsoleteFilesAbsent(storage.probe))
    }
}

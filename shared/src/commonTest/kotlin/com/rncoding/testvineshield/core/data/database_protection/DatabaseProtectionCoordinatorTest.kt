package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class DatabaseProtectionCoordinatorTest {
    private class Fixture(plaintext: Boolean = true) : DatabaseProtectionSession, DatabaseProtectionExclusiveAccess {
        var held = false
        val events = mutableListOf<String>()
        val borrowed = mutableListOf<OwnedDatabaseKey>()
        var state = DatabaseBootstrapInventory(
            DatabaseFileState(if (plaintext) DatabaseFileKind.PlaintextHeader else DatabaseFileKind.Missing),
            DatabaseFileState(DatabaseFileKind.Missing), DatabaseFileState(DatabaseFileKind.Missing),
            DatabaseKeyPresence.Missing, ProtectionJournal.Missing
        )
        var fail: String? = null
        var cancel: String? = null
        var uncertainCommit: ProtectionPhase? = null
        var createResult: DatabaseKeyCreationResult? = null
        var loadResult: DatabaseKeyLoadResult? = null
        var publish = true
        var mutationCount = 0
        private fun event(name: String): Boolean {
            check(held)
            events += name
            if (cancel == name) throw CancellationException("Interrupted", null)
            if (fail == "throw:$name") error("secret key path must not escape")
            return fail != name
        }
        private fun key() = OwnedDatabaseKey(ByteArray(32) { 7 }).also { borrowed += it }
        override val keys = object : DatabaseKeyRepository {
            override suspend fun load(): DatabaseKeyLoadResult {
                event("load")
                return loadResult ?: DatabaseKeyLoadResult.Available(key())
            }
            override suspend fun createCandidate(): DatabaseKeyCreationResult {
                event("create-key"); mutationCount++
                return createResult ?: DatabaseKeyCreationResult.Created(key()).also {
                    state = state.copy(key = DatabaseKeyPresence.Available)
                }
            }
        }
        override suspend fun <T> withSession(block: suspend (DatabaseProtectionSession) -> T): T {
            check(!held); held = true
            return try { block(this) } finally { held = false }
        }
        override suspend fun inspect(): DatabaseBootstrapInventory { event("inspect"); return state }
        override fun commit(expected: ProtectionJournal.Record?, next: ProtectionJournal.Record): JournalCommit {
            event("commit:${next.phase}"); mutationCount++
            assertEquals(expected, state.journal as? ProtectionJournal.Record)
            state = state.copy(journal = next)
            return if (uncertainCommit == next.phase) JournalCommit.Uncertain else JournalCommit.Confirmed
        }
        override suspend fun validatePlaintext() = event("validate-source")
        override suspend fun buildCandidate(source: ProtectionSource, key: OwnedDatabaseKey) {
            event("build"); mutationCount++; key.withBytes { assertEquals(7, it[0].toInt()) }
            if (publish) state = state.copy(candidate = DatabaseFileState(DatabaseFileKind.Opaque))
        }
        override suspend fun verifyCopy(source: ProtectionSource, key: OwnedDatabaseKey) = event("verify-copy")
        override suspend fun migrateAndVerify(source: ProtectionSource, key: OwnedDatabaseKey) = event("migrate")
        override suspend fun cleanupVerified(key:OwnedDatabaseKey):Boolean=true
        override suspend fun verifyActive(key: OwnedDatabaseKey) = event("verify-active")
        suspend fun run(): DatabaseProtectionOutcome = DatabaseProtectionCoordinator(this).run()
        fun active(phase: ProtectionPhase = ProtectionPhase.Active) {
            state = state.copy(candidate = DatabaseFileState(DatabaseFileKind.Opaque),
                key = DatabaseKeyPresence.Available, journal = ProtectionJournal.Record(ProtectionSource.Plaintext, phase))
        }
        fun assertReleased() {
            assertFalse(held)
            borrowed.forEach { assertFailsWith<IllegalStateException> { it.withBytes { } } }
        }
    }

    @Test fun plaintextConversionRequiresEveryProofBeforeActivation() = runBlocking {
        val f = Fixture()
        assertEquals(DatabaseProtectionOutcome.VerifiedActive(true), f.run())
        assertEquals(listOf("validate-source", "commit:Preparing", "create-key", "load", "build",
            "load", "verify-copy", "commit:Copying", "load", "verify-copy", "commit:Verified",
            "load", "migrate", "commit:Active", "load", "verify-active"), f.events.filter { it != "inspect" })
        assertEquals(DatabaseFileKind.PlaintextHeader, f.state.source.kind)
        f.assertReleased()
    }
    @Test fun freshInstallationSkipsPlaintextValidationButRequiresCandidateProofs() = runBlocking {
        val f = Fixture(false)
        assertEquals(DatabaseProtectionOutcome.VerifiedActive(false), f.run())
        assertFalse("validate-source" in f.events)
        assertTrue("verify-copy" in f.events); assertTrue("migrate" in f.events)
        f.assertReleased()
    }
    @Test fun invalidOriginalNeverCreatesKeyOrIntent() = runBlocking {
        val f = Fixture(); f.fail = "validate-source"
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.InvalidCopy), f.run())
        assertEquals(0, f.mutationCount); f.assertReleased()
    }
    @Test fun ambiguousInventoryStopsBeforeMutations() = runBlocking {
        val f = Fixture(); f.state = f.state.copy(unrecognizedFiles = setOf("unknown"))
        assertEquals(DatabaseProtectionOutcome.Recovery(DatabaseRecoveryReason.UnrecognizedFiles), f.run())
        assertEquals(0, f.mutationCount); f.assertReleased()
    }
    @Test fun uncertainIntentDoesNotCreateKeyInSameAttempt() = runBlocking {
        val f = Fixture(); f.uncertainCommit = ProtectionPhase.Preparing
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.JournalNotConfirmed), f.run())
        assertFalse("create-key" in f.events); f.assertReleased()
    }
    @Test fun uncertainKeyCreationNeverBuilds() = runBlocking {
        val f = Fixture(); f.createResult = DatabaseKeyCreationResult.Uncertain
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.KeyCreationUncertain), f.run())
        assertFalse("build" in f.events); f.assertReleased()
    }
    @Test fun missingKeyForActiveCandidateNeverRegeneratesOrFallsBack() = runBlocking {
        val f = Fixture(); f.active(); f.state = f.state.copy(key = DatabaseKeyPresence.Missing)
        assertEquals(DatabaseProtectionOutcome.Recovery(DatabaseRecoveryReason.MissingKey), f.run())
        assertEquals(0, f.mutationCount); f.assertReleased()
    }
    @Test fun keyDisappearingBetweenInventoryAndLoadStops() = runBlocking {
        val f = Fixture(); f.active(); f.loadResult = DatabaseKeyLoadResult.Missing
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.MissingKey), f.run())
        assertEquals(0, f.mutationCount); f.assertReleased()
    }
    @Test fun partialCandidateIsPreservedWithoutBuildOrReset() = runBlocking {
        val f = Fixture(); f.active(ProtectionPhase.Copying)
        f.state = f.state.copy(candidate = DatabaseFileState(DatabaseFileKind.Empty))
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.IncompleteCandidate), f.run())
        assertEquals(0, f.mutationCount); f.assertReleased()
    }
    @Test fun badCopyNeverRecordsVerifiedOrMigrates() = runBlocking {
        val f = Fixture(); f.active(ProtectionPhase.Copying); f.fail = "verify-copy"
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.InvalidCopy), f.run())
        assertFalse("migrate" in f.events); assertEquals(0, f.mutationCount); f.assertReleased()
    }
    @Test fun interruptedPublicationIsVerifiedWithoutRebuilding() = runBlocking {
        val f = Fixture(); f.active(ProtectionPhase.Preparing)
        assertEquals(DatabaseProtectionOutcome.VerifiedActive(true), f.run())
        assertFalse("build" in f.events); assertFalse("create-key" in f.events); f.assertReleased()
    }
    @Test fun unprovenMigrationNeverActivates() = runBlocking {
        val f = Fixture(); f.active(ProtectionPhase.Verified); f.fail = "migrate"
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.MigrationNotVerified), f.run())
        assertEquals(0, f.mutationCount); f.assertReleased()
    }
    @Test fun uncertainActivationRequiresIndependentVerificationOnNextRun() = runBlocking {
        val f = Fixture(); f.active(ProtectionPhase.Verified); f.uncertainCommit = ProtectionPhase.Active
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.JournalNotConfirmed), f.run())
        assertFalse("verify-active" in f.events)
        assertEquals(DatabaseProtectionOutcome.VerifiedActive(true), f.run())
        assertEquals(1, f.events.count { it == "migrate" }); f.assertReleased()
    }
    @Test fun activeMarkerDoesNotReplaceRealVerification() = runBlocking {
        val f = Fixture(); f.active(); f.fail = "verify-active"
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.ActiveNotVerified), f.run())
        assertEquals(0, f.mutationCount); f.assertReleased()
    }
    @Test fun cleanedMarkerIsNotRewrittenAndStillRequiresVerification() = runBlocking {
        val f = Fixture(); f.active(ProtectionPhase.Cleaned)
        f.state = f.state.copy(source = DatabaseFileState(DatabaseFileKind.Missing))
        assertEquals(DatabaseProtectionOutcome.VerifiedActive(false), f.run())
        assertEquals(0, f.mutationCount); assertTrue("verify-active" in f.events); f.assertReleased()
    }
    @Test fun cancellationReleasesKeyAndExclusiveSessionWithoutActivation() = runBlocking {
        val f = Fixture(); f.active(ProtectionPhase.Verified); f.cancel = "migrate"
        assertFailsWith<CancellationException> { f.run() }
        assertEquals(ProtectionPhase.Verified, (f.state.journal as ProtectionJournal.Record).phase)
        f.assertReleased()
    }
    @Test fun exceptionIsSanitizedAndNeverTriggersAnotherMutation() = runBlocking {
        val f = Fixture(); f.active(ProtectionPhase.Verified); f.fail = "throw:migrate"
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.OperationFailed), f.run())
        assertEquals(0, f.mutationCount); f.assertReleased()
    }
    @Test fun nonProgressingAdapterHasBoundedAttempts() = runBlocking {
        val f = Fixture(); f.publish = false
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.ProgressLimit), f.run())
        assertEquals(1, f.events.count { it == "build" }); f.assertReleased()
    }
}

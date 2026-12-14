package com.rncoding.testvineshield.core.data.database_protection

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.rncoding.testvineshield.core.domain.database_protection.*
import io.github.pasichdev.sealite.SealiteDriver
import io.github.pasichdev.sealite.SealiteKey
import kotlin.test.*

/** Test-only completed-operation boundaries, not process death or a filesystem/VFS fault model.
 * Wrappers supply a fresh disposable root, real native exclusion/storage and real Room schema. */
internal class ProtectionInterruptionChecks(
    private val storage: ProtectionBackendStorage,
    private val seed: suspend (Boolean) -> Unit,
    private val readFixtureFile: (String, Int) -> ByteArray,
    private val access: (DatabaseKeyRepository) -> DatabaseProtectionExclusiveAccess
) {
    private enum class KeyMode { Normal, Missing, Unavailable, Wrong }
    private class Keys : DatabaseKeyRepository {
        var created = 0
        var mode = KeyMode.Normal
        override suspend fun load(): DatabaseKeyLoadResult = when {
            mode == KeyMode.Unavailable -> DatabaseKeyLoadResult.Unavailable
            mode == KeyMode.Missing || created == 0 -> DatabaseKeyLoadResult.Missing
            else -> DatabaseKeyLoadResult.Available(OwnedDatabaseKey(ByteArray(32) { if (mode == KeyMode.Wrong) 9 else 7 }))
        }
        override suspend fun createCandidate(): DatabaseKeyCreationResult {
            check(mode == KeyMode.Normal) { "Denied key mode must never generate a replacement." }
            if (created != 0) return DatabaseKeyCreationResult.AlreadyExists
            created++
            return DatabaseKeyCreationResult.Created(OwnedDatabaseKey(ByteArray(32) { 7 }))
        }
    }
    private enum class Boundary { BeforeCopy, AfterCopy, AfterCopying, AfterVerified, AfterMigration, AfterActive }
    private class InjectedStop : IllegalStateException("Synthetic completed-operation interruption")
    private fun interrupted(keys: Keys, boundary: Boundary): DatabaseProtectionExclusiveAccess =
        object : DatabaseProtectionExclusiveAccess {
            override suspend fun <T> withSession(block: suspend (DatabaseProtectionSession) -> T): T =
                access(keys).withSession { real ->
                    block(object : DatabaseProtectionSession by real {
                        override suspend fun buildCandidate(source: ProtectionSource, key: OwnedDatabaseKey) {
                            if (boundary == Boundary.BeforeCopy) throw InjectedStop()
                            real.buildCandidate(source, key)
                            if (boundary == Boundary.AfterCopy) throw InjectedStop()
                        }
                        override suspend fun migrateAndVerify(source: ProtectionSource, key: OwnedDatabaseKey): Boolean {
                            val result = real.migrateAndVerify(source, key)
                            if (boundary == Boundary.AfterMigration && result) throw InjectedStop()
                            return result
                        }
                        override fun commit(expected: ProtectionJournal.Record?, next: ProtectionJournal.Record): JournalCommit {
                            val result = real.commit(expected, next)
                            val stop = when (boundary) {
                                Boundary.AfterCopying -> ProtectionPhase.Copying
                                Boundary.AfterVerified -> ProtectionPhase.Verified
                                Boundary.AfterActive -> ProtectionPhase.Active
                                else -> null
                            }
                            if (result == JournalCommit.Confirmed && next.phase == stop) throw InjectedStop()
                            return result
                        }
                    })
                }
        }
    private fun bytes(name: String): ByteArray {
        require(name in setOf(DatabaseProtectionLayout.SOURCE, DatabaseProtectionLayout.CANDIDATE, DatabaseProtectionLayout.JOURNAL))
        val node = storage.probe.read(name, 0)
        assertEquals(ProbeKind.Regular, node.kind)
        assertTrue(node.length in 1..8 * 1024 * 1024L)
        val result = readFixtureFile(name, node.length.toInt())
        assertEquals(node.length, result.size.toLong(), "Fixture snapshot must include the complete file")
        return result
    }
    private fun record(): ProtectionJournal.Record = assertIs<ProtectionJournal.Record>(
        ProtectionJournalCodec.decode(bytes(DatabaseProtectionLayout.JOURNAL)))
    private fun accounts(connection: SQLiteConnection): List<List<String>> =
        connection.prepare("SELECT user_id,user_email,pass_hash,pass_salt FROM user ORDER BY user_id").use { statement ->
            buildList {
                while (statement.step()) add(listOf(statement.getLong(0).toString(), statement.getText(1), statement.getText(2), statement.getText(3)))
            }
        }
    private fun sourceAccounts(): List<List<String>> =
        BundledSQLiteDriver().open(storage.path(ProtectionDatabaseFile.Source), 1).use { accounts(it) }
    private fun assertProtectedAccounts(expected: List<List<String>>) {
        OwnedDatabaseKey(ByteArray(32) { 7 }).use { key ->
            key.withBytes { SealiteKey.raw(it) }.use { secret ->
                SealiteDriver(secret).use { driver ->
                    driver.open(storage.path(ProtectionDatabaseFile.Candidate), 1).use { assertEquals(expected, accounts(it)) }
                }
            }
        }
    }
    private suspend fun restartBoundary(boundary: Boundary, phase: ProtectionPhase) {
        seed(boundary == Boundary.AfterMigration)
        val expected = sourceAccounts()
        assertEquals(2, expected.size)
        val original = bytes(DatabaseProtectionLayout.SOURCE)
        val keys = Keys()
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.OperationFailed), DatabaseProtectionCoordinator(interrupted(keys, boundary)).run())
        assertEquals(phase, record().phase)
        assertEquals(1, keys.created)
        assertContentEquals(original, bytes(DatabaseProtectionLayout.SOURCE))
        if (boundary == Boundary.BeforeCopy) assertFalse(storage.hasFootprint(ProtectionDatabaseFile.Candidate))
        // A newly acquired native session, with the original persisted test key, repeats proofs.
        repeat(2) {
            assertEquals(DatabaseProtectionOutcome.VerifiedActive(true), DatabaseProtectionCoordinator(access(keys)).run())
            assertProtectedAccounts(expected)
            assertContentEquals(original, bytes(DatabaseProtectionLayout.SOURCE))
            assertEquals(1, keys.created)
        }
    }
    suspend fun beforeCopyRestartsWithoutReplacingKey() = restartBoundary(Boundary.BeforeCopy, ProtectionPhase.Preparing)
    suspend fun completedCopyBeforeMarkerResumes() = restartBoundary(Boundary.AfterCopy, ProtectionPhase.Preparing)
    suspend fun copyingMarkerRestartsWithBothAccounts() = restartBoundary(Boundary.AfterCopying, ProtectionPhase.Copying)
    suspend fun verifiedMarkerRepeatsProofOnRestart() = restartBoundary(Boundary.AfterVerified, ProtectionPhase.Verified)
    suspend fun completedMigrationBeforeActivationResumes() = restartBoundary(Boundary.AfterMigration, ProtectionPhase.Verified)
    suspend fun activeMarkerRestartsWithoutRecopying() = restartBoundary(Boundary.AfterActive, ProtectionPhase.Active)

    private suspend fun deniedKey(mode: KeyMode, expectedOutcome: DatabaseProtectionOutcome) {
        seed(false)
        val expected = sourceAccounts()
        val keys = Keys()
        assertEquals(DatabaseProtectionOutcome.VerifiedActive(true), DatabaseProtectionCoordinator(access(keys)).run())
        val names = listOf(DatabaseProtectionLayout.SOURCE, DatabaseProtectionLayout.CANDIDATE, DatabaseProtectionLayout.JOURNAL)
        val before = names.associateWith(::bytes)
        keys.mode = mode
        repeat(2) {
            assertEquals(expectedOutcome, DatabaseProtectionCoordinator(access(keys)).run())
            names.forEach { assertContentEquals(before.getValue(it), bytes(it), it) }
            assertEquals(1, keys.created)
        }
        keys.mode = KeyMode.Normal
        assertEquals(DatabaseProtectionOutcome.VerifiedActive(true), DatabaseProtectionCoordinator(access(keys)).run())
        assertProtectedAccounts(expected)
        assertEquals(1, keys.created)
    }
    suspend fun missingKeyStopsWithoutOverwritingFiles() = deniedKey(KeyMode.Missing,
        DatabaseProtectionOutcome.Recovery(DatabaseRecoveryReason.MissingKey))
    suspend fun unavailableKeyStopsWithoutOverwritingFiles() = deniedKey(KeyMode.Unavailable,
        DatabaseProtectionOutcome.Recovery(DatabaseRecoveryReason.KeyUnavailable))
    suspend fun wrongKeyStopsWithoutOverwritingFiles() = deniedKey(KeyMode.Wrong,
        DatabaseProtectionOutcome.Stopped(BootstrapStop.OperationFailed))

    suspend fun emptyCandidateInterruptionPreservesRecoveryState() {
        seed(false)
        val original = bytes(DatabaseProtectionLayout.SOURCE)
        val keys = Keys()
        val reserved = object : DatabaseProtectionExclusiveAccess {
            override suspend fun <T> withSession(block: suspend (DatabaseProtectionSession) -> T): T =
                access(keys).withSession { real ->
                    block(object : DatabaseProtectionSession by real {
                        override suspend fun buildCandidate(source: ProtectionSource, key: OwnedDatabaseKey) {
                            storage.reserveEmpty(ProtectionDatabaseFile.Candidate)
                            throw InjectedStop()
                        }
                    })
                }
        }
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.OperationFailed), DatabaseProtectionCoordinator(reserved).run())
        val marker = bytes(DatabaseProtectionLayout.JOURNAL)
        repeat(2) {
            assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.IncompleteCandidate), DatabaseProtectionCoordinator(access(keys)).run())
            val node = storage.probe.read(DatabaseProtectionLayout.CANDIDATE, 0)
            assertEquals(ProbeKind.Regular, node.kind)
            assertEquals(0L, node.length)
            assertContentEquals(original, bytes(DatabaseProtectionLayout.SOURCE))
            assertContentEquals(marker, bytes(DatabaseProtectionLayout.JOURNAL))
            assertEquals(1, keys.created)
        }
    }

    suspend fun completedCleanupBeforeCallerReturnsReopensCleaned() {
        seed(false)
        val expected = sourceAccounts()
        val keys = Keys()
        assertEquals(DatabaseProtectionOutcome.VerifiedActive(true), DatabaseProtectionCoordinator(access(keys)).run())
        assertFailsWith<InjectedStop> {
            access(keys).withSession { session ->
                OwnedDatabaseKey(ByteArray(32) { 7 }).use { assertTrue(session.cleanupVerified(it)) }
                throw InjectedStop()
            }
        }
        assertEquals(ProtectionPhase.Cleaned, record().phase)
        assertTrue(obsoleteFilesAbsent(storage.probe))
        repeat(2) {
            assertEquals(DatabaseProtectionOutcome.VerifiedActive(false), DatabaseProtectionCoordinator(access(keys)).run())
            assertProtectedAccounts(expected)
            assertTrue(obsoleteFilesAbsent(storage.probe))
            assertEquals(1, keys.created)
        }
    }
}

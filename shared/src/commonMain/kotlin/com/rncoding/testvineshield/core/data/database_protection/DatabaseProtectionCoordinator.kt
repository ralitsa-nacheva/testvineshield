package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Internal integration ports, not a second file/SQLite implementation. */
internal interface DatabaseProtectionExclusiveAccess {
    /**
     * Before invoking block, exclude ALL app/worker Room pools and cooperating processes.
     * Hold that exclusion and the native journal session until block returns; close all native
     * handles before releasing it. A mutex around journal writes alone is insufficient.
     */
    suspend fun <T> withSession(block: suspend (DatabaseProtectionSession) -> T): T
}

internal interface DatabaseProtectionSession {
    val keys: DatabaseKeyRepository
    suspend fun inspect(): DatabaseBootstrapInventory
    fun commit(expected: ProtectionJournal.Record?, next: ProtectionJournal.Record): JournalCommit

    /** Read-only full SQLite/schema/version/integrity/FK validation; includes committed WAL. */
    suspend fun validatePlaintext(): Boolean

    /** Exclusive non-overwriting publication; source, key and existing candidates are preserved. */
    suspend fun buildCandidate(source: ProtectionSource, key: OwnedDatabaseKey)

    /**
     * Independently reopen with the persisted key. Check cipher status/HMAC, SQLite integrity/FKs,
     * full schema and typed values for ALL accounts, metadata and sequences against the quiesced
     * original; fresh candidates must match a newly created Room database. No portable-backup filter.
     * Preserve the original schema version here. Never infer success from headers or journal alone.
     */
    suspend fun verifyCopy(source: ProtectionSource, key: OwnedDatabaseKey): Boolean

    /**
     * Apply the existing Room migrations to the candidate only, validate current Room schema and
     * prove all source data survived those migrations. Must also verify an already migrated candidate
     * after interruption. Return false when that proof is unavailable; never rebuild the candidate.
     */
    suspend fun migrateAndVerify(source: ProtectionSource, key: OwnedDatabaseKey): Boolean

    /** Independently reopen, verify encryption/integrity/FKs/current Room schema; never create. */
    suspend fun verifyActive(key: OwnedDatabaseKey): Boolean

    /** Under exclusion, verify current protected state, remove fixed obsolete paths durably,
     * then confirm Cleaned. Called before opening the retained application pool. */
    suspend fun cleanupVerified(key: OwnedDatabaseKey): Boolean
}

internal enum class BootstrapStop {
    IncompleteCandidate, InvalidCopy, MigrationNotVerified, ActiveNotVerified,
    KeyCreationUncertain, KeyUnavailable, MissingKey, JournalNotConfirmed, CleanupNotConfirmed,
    InvalidSessionState, ProgressLimit, OperationFailed
}

internal sealed interface DatabaseProtectionOutcome {
    /** Verification only, not a retained open-database lease or permission to delete the original. */
    data class VerifiedActive(val cleanupPending: Boolean) : DatabaseProtectionOutcome
    data class Recovery(val reason: DatabaseRecoveryReason) : DatabaseProtectionOutcome
    data class Stopped(val reason: BootstrapStop) : DatabaseProtectionOutcome
}

/**
 * No production binding until the native ports satisfy their full contracts. No deletion/reset,
 * plaintext fallback, key regeneration for existing candidates, or automatic uncertain-write retry.
 */
internal class DatabaseProtectionCoordinator(private val exclusive: DatabaseProtectionExclusiveAccess) {
    suspend fun run(): DatabaseProtectionOutcome = try {
        exclusive.withSession { advance(it) }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { DatabaseProtectionOutcome.Stopped(BootstrapStop.OperationFailed) }

    internal suspend fun advance(session: DatabaseProtectionSession): DatabaseProtectionOutcome {
        // Bound repeated observations even if a faulty adapter reports no durable progress.
        var previous: DatabaseBootstrapInventory? = null
        repeat(16) {
            currentCoroutineContext().ensureActive()
            val state = session.inspect()
            if (state == previous) return DatabaseProtectionOutcome.Stopped(BootstrapStop.ProgressLimit)
            previous = state
            val record = state.journal as? ProtectionJournal.Record
            fun commit(next: ProtectionJournal.Record): Boolean =
                session.commit(record, next) == JournalCommit.Confirmed
            fun stopped(reason: BootstrapStop) = DatabaseProtectionOutcome.Stopped(reason)
            when (val decision = DatabaseBootstrapPlanner.decide(state, writersQuiesced = true)) {
                is DatabaseBootstrapDecision.Recover -> return DatabaseProtectionOutcome.Recovery(decision.reason)
                DatabaseBootstrapDecision.QuiesceWriters -> return stopped(BootstrapStop.InvalidSessionState)
                DatabaseBootstrapDecision.RecordFreshIntent -> {
                    if (!commit(ProtectionJournal.Record(ProtectionSource.Fresh, ProtectionPhase.Preparing)))
                        return stopped(BootstrapStop.JournalNotConfirmed)
                }
                DatabaseBootstrapDecision.ValidatePlaintextThenRecordIntent -> {
                    if (!session.validatePlaintext()) return stopped(BootstrapStop.InvalidCopy)
                    currentCoroutineContext().ensureActive()
                    if (!commit(ProtectionJournal.Record(ProtectionSource.Plaintext, ProtectionPhase.Preparing)))
                        return stopped(BootstrapStop.JournalNotConfirmed)
                }
                DatabaseBootstrapDecision.PrepareKeyForRecordedIntent -> {
                    when (val created = session.keys.createCandidate()) {
                        is DatabaseKeyCreationResult.Created -> created.key.close()
                        DatabaseKeyCreationResult.AlreadyExists -> Unit // Reinspect and load; never use an assumed key.
                        DatabaseKeyCreationResult.Uncertain -> return stopped(BootstrapStop.KeyCreationUncertain)
                        DatabaseKeyCreationResult.Unavailable -> return stopped(BootstrapStop.KeyUnavailable)
                    }
                }
                DatabaseBootstrapDecision.InspectIncompleteCandidate -> return stopped(BootstrapStop.IncompleteCandidate)
                else -> {
                    val loaded = session.keys.load()
                    if (loaded == DatabaseKeyLoadResult.Missing) return stopped(BootstrapStop.MissingKey)
                    if (loaded !is DatabaseKeyLoadResult.Available) return stopped(BootstrapStop.KeyUnavailable)
                    try {
                        when (decision) {
                            is DatabaseBootstrapDecision.BuildCandidate -> {
                                session.buildCandidate(decision.source, loaded.key)
                                // Publication may have completed before interruption. Reinspect before recording any phase.
                            }
                            is DatabaseBootstrapDecision.VerifyCandidate -> {
                                if (record == null) return stopped(BootstrapStop.InvalidSessionState)
                                val nextPhase = when (decision.phase) {
                                    ProtectionPhase.Preparing, ProtectionPhase.Copying -> {
                                        if (!session.verifyCopy(record.source, loaded.key)) return stopped(BootstrapStop.InvalidCopy)
                                        if (decision.phase == ProtectionPhase.Preparing) ProtectionPhase.Copying else ProtectionPhase.Verified
                                    }
                                    ProtectionPhase.Verified -> {
                                        if (!session.migrateAndVerify(record.source, loaded.key)) return stopped(BootstrapStop.MigrationNotVerified)
                                        ProtectionPhase.Active
                                    }
                                    ProtectionPhase.Active, ProtectionPhase.Cleaned ->
                                        return stopped(BootstrapStop.InvalidSessionState)
                                }
                                currentCoroutineContext().ensureActive()
                                if (!commit(record.copy(phase = nextPhase))) return stopped(BootstrapStop.JournalNotConfirmed)
                            }
                            is DatabaseBootstrapDecision.VerifyActive -> {
                                if (!session.verifyActive(loaded.key)) return stopped(BootstrapStop.ActiveNotVerified)
                                currentCoroutineContext().ensureActive()
                                return DatabaseProtectionOutcome.VerifiedActive(decision.cleanupPending)
                            }
                        }
                    } finally { loaded.key.close() }
                }
            }
        }
        return DatabaseProtectionOutcome.Stopped(BootstrapStop.ProgressLimit)
    }
}

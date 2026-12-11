package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*

/** Deterministic recovery policy. An inventory is not an atomic snapshot and must be revalidated. */
object DatabaseBootstrapPlanner {
    fun decide(state: DatabaseBootstrapInventory, writersQuiesced: Boolean = false): DatabaseBootstrapDecision {
        fun recover(reason: DatabaseRecoveryReason) = DatabaseBootstrapDecision.Recover(reason)
        if (!writersQuiesced) return DatabaseBootstrapDecision.QuiesceWriters
        if (state.storageUnavailable || (listOf(state.source, state.candidate, state.alternate) + state.references).any { it.kind == DatabaseFileKind.Unavailable })
            return recover(DatabaseRecoveryReason.StorageUnavailable)
        if (state.alternate.hasAnyFile) return recover(DatabaseRecoveryReason.AlternateDatabasePath)
        if (state.unrecognizedFiles.isNotEmpty()) return recover(DatabaseRecoveryReason.UnrecognizedFiles)
        if (state.journal == ProtectionJournal.Invalid) return recover(DatabaseRecoveryReason.InvalidJournal)
        if (state.key == DatabaseKeyPresence.Unavailable) return recover(DatabaseRecoveryReason.KeyUnavailable)
        val referencesPresent = state.references.any { it.hasAnyFile }
        if (state.references.any { it.kind == DatabaseFileKind.PlaintextHeader }) return recover(DatabaseRecoveryReason.PlaintextReference)
        if (referencesPresent && state.journal !is ProtectionJournal.Record) return recover(DatabaseRecoveryReason.UntrackedReferences)
        val source = state.source; val candidate = state.candidate
        val journal = state.journal
        if (journal == ProtectionJournal.Missing) {
            if (candidate.hasAnyFile) return recover(DatabaseRecoveryReason.UntrackedCandidate)
            if (source.kind == DatabaseFileKind.Missing && source.sidecars.isNotEmpty()) return recover(DatabaseRecoveryReason.OrphanSourceSidecars)
            if (source.kind == DatabaseFileKind.Empty) return recover(DatabaseRecoveryReason.EmptySource)
            if (source.kind == DatabaseFileKind.Opaque) return recover(DatabaseRecoveryReason.UnknownSourceFormat)
            if (state.key == DatabaseKeyPresence.Available) return recover(DatabaseRecoveryReason.OrphanKey)
            return if (source.kind == DatabaseFileKind.PlaintextHeader) DatabaseBootstrapDecision.ValidatePlaintextThenRecordIntent
                else DatabaseBootstrapDecision.RecordFreshIntent
        }
        journal as ProtectionJournal.Record
        if (referencesPresent && !candidate.hasAnyFile) return recover(DatabaseRecoveryReason.MissingCandidate)
        val active = journal.phase == ProtectionPhase.Active || journal.phase == ProtectionPhase.Cleaned
        if (journal.source == ProtectionSource.Fresh && source.hasAnyFile) return recover(DatabaseRecoveryReason.SourceMismatch)
        if (journal.source == ProtectionSource.Plaintext) {
            if (!active && source.kind != DatabaseFileKind.PlaintextHeader) return recover(DatabaseRecoveryReason.SourceMismatch)
            if (active && source.kind !in setOf(DatabaseFileKind.PlaintextHeader, DatabaseFileKind.Missing)) return recover(DatabaseRecoveryReason.SourceMismatch)
            if (source.kind == DatabaseFileKind.Missing && source.sidecars.isNotEmpty()) return recover(DatabaseRecoveryReason.OrphanSourceSidecars)
        }
        if (journal.phase == ProtectionPhase.Cleaned && (source.hasAnyFile || referencesPresent)) return recover(DatabaseRecoveryReason.CleanupStateMismatch)
        if (candidate.kind == DatabaseFileKind.PlaintextHeader) return recover(DatabaseRecoveryReason.PlaintextCandidate)
        if (state.key == DatabaseKeyPresence.Missing) {
            return if (journal.phase == ProtectionPhase.Preparing && !candidate.hasAnyFile && !referencesPresent)
                DatabaseBootstrapDecision.PrepareKeyForRecordedIntent else recover(DatabaseRecoveryReason.MissingKey)
        }
        if (active) {
            if (candidate.kind != DatabaseFileKind.Opaque) return recover(DatabaseRecoveryReason.MissingCandidate)
            return DatabaseBootstrapDecision.VerifyActive(cleanupPending = source.hasAnyFile || referencesPresent)
        }
        if (candidate.kind == DatabaseFileKind.Empty || (candidate.kind == DatabaseFileKind.Missing && candidate.sidecars.isNotEmpty()))
            return DatabaseBootstrapDecision.InspectIncompleteCandidate
        if (candidate.kind == DatabaseFileKind.Opaque) return DatabaseBootstrapDecision.VerifyCandidate(journal.phase)
        return if (journal.phase == ProtectionPhase.Preparing) DatabaseBootstrapDecision.BuildCandidate(journal.source)
            else recover(DatabaseRecoveryReason.MissingCandidate)
    }
}

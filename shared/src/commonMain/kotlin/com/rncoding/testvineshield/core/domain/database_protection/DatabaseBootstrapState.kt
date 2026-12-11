package com.rncoding.testvineshield.core.domain.database_protection

/** Header observations are clues only. Opaque is not proof of encryption or a valid database. */
enum class DatabaseFileKind { Missing, Empty, PlaintextHeader, Opaque, Unavailable }
data class DatabaseFileState(val kind: DatabaseFileKind, val sidecars: Set<String> = emptySet()) {
    val hasAnyFile: Boolean get() = kind != DatabaseFileKind.Missing || sidecars.isNotEmpty()
}
enum class DatabaseKeyPresence { Missing, Available, Unavailable }
enum class ProtectionPhase { Preparing, Copying, Verified, Active, Cleaned }
enum class ProtectionSource { Fresh, Plaintext }
sealed interface ProtectionJournal {
    data object Missing : ProtectionJournal
    data object Invalid : ProtectionJournal
    data class Record(val source: ProtectionSource, val phase: ProtectionPhase) : ProtectionJournal
}
data class DatabaseBootstrapInventory(
    val source: DatabaseFileState,
    val candidate: DatabaseFileState,
    val alternate: DatabaseFileState,
    val key: DatabaseKeyPresence,
    val journal: ProtectionJournal,
    val unrecognizedFiles: Set<String> = emptySet(),
    val storageUnavailable: Boolean = false,
    val references: List<DatabaseFileState> = emptyList()
)

enum class DatabaseRecoveryReason {
    StorageUnavailable, AlternateDatabasePath, UnrecognizedFiles, InvalidJournal,
    KeyUnavailable, MissingKey, OrphanKey, UntrackedCandidate, UnknownSourceFormat,
    EmptySource, OrphanSourceSidecars, SourceMismatch, PlaintextCandidate,
    MissingCandidate, CleanupStateMismatch, UntrackedReferences, PlaintextReference
}

/** Recommendations only: no step is an instruction to bypass native validation or mutate files. */
sealed interface DatabaseBootstrapDecision {
    data object QuiesceWriters : DatabaseBootstrapDecision
    data object RecordFreshIntent : DatabaseBootstrapDecision
    data object ValidatePlaintextThenRecordIntent : DatabaseBootstrapDecision
    data object PrepareKeyForRecordedIntent : DatabaseBootstrapDecision
    data class BuildCandidate(val source: ProtectionSource) : DatabaseBootstrapDecision
    data class VerifyCandidate(val phase: ProtectionPhase) : DatabaseBootstrapDecision
    data object InspectIncompleteCandidate : DatabaseBootstrapDecision
    data class VerifyActive(val cleanupPending: Boolean) : DatabaseBootstrapDecision
    data class Recover(val reason: DatabaseRecoveryReason) : DatabaseBootstrapDecision
}

interface DatabaseBootstrapInventoryRepository {
    /** No database open, key creation, journal write, recovery, rename or cleanup. */
    suspend fun inspect(): DatabaseBootstrapInventory
}

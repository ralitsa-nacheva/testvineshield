package com.rncoding.testvineshield.core.domain.database_protection

/** Owned, short-lived secret. Not serializable, a data class, or part of portable backups. */
class OwnedDatabaseKey internal constructor(private val bytes: ByteArray) : AutoCloseable {
    private var closed = false
    init { require(bytes.size == 32 && bytes.any { it != 0.toByte() }) }

    /** The temporary copy is wiped even when the consumer throws. Do not retain it. */
    fun <T> withBytes(block: (ByteArray) -> T): T {
        check(!closed) { "Database key is closed." }
        val temporary = bytes.copyOf()
        return try { block(temporary) } finally { temporary.fill(0) }
    }

    override fun close() { bytes.fill(0); closed = true }
    override fun toString(): String = "OwnedDatabaseKey([REDACTED])"
}

sealed interface DatabaseKeyLoadResult {
    data object Missing : DatabaseKeyLoadResult
    class Available(val key: OwnedDatabaseKey) : DatabaseKeyLoadResult
    data object Unavailable : DatabaseKeyLoadResult
}

sealed interface DatabaseKeyCreationResult {
    class Created(val key: OwnedDatabaseKey) : DatabaseKeyCreationResult
    data object AlreadyExists : DatabaseKeyCreationResult
    /** A write may have happened. Preserve all records; inspect on the next explicit recovery step. */
    data object Uncertain : DatabaseKeyCreationResult
    data object Unavailable : DatabaseKeyCreationResult
}

interface DatabaseKeyRepository {
    /** Read only. Missing is never permission to regenerate a key for an existing database. */
    suspend fun load(): DatabaseKeyLoadResult

    /**
     * Explicit candidate preparation only. A future bootstrap coordinator must first classify
     * database/source/sidecar/marker state and quiesce writers. This does not open or activate a DB.
     * No production startup calls this in P06B. Never call it to recover a missing/unreadable key.
     */
    suspend fun createCandidate(): DatabaseKeyCreationResult
    // Deliberately no delete/reset/clear/overwrite API; shared across all local accounts.
}

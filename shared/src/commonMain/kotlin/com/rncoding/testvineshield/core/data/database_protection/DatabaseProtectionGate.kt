package com.rncoding.testvineshield.core.data.database_protection

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Serializes cooperating database sessions and protection sessions. Not bound to DI in P06D.
 * A database session must hold the gate for its entire lifetime and close Room before releasing it.
 * Existing app/worker opens do not use this gate yet; it is not permission to convert a live store.
 */
internal class DatabaseProtectionGate {
    private val lock = Mutex()
    suspend fun <T> withDatabaseSession(block: suspend () -> T): T = lock.withLock { block() }
    suspend fun <T> withProtectionSession(block: suspend () -> T): T = lock.withLock { block() }
}

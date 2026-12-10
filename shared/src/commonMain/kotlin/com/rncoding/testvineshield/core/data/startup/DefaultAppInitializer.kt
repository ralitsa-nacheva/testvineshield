package com.rncoding.testvineshield.core.data.startup

import com.rncoding.testvineshield.core.domain.startup.AppInitializer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Keep database/DAO resolution inside this deferred block, after any future protection bootstrap. */
class DefaultAppInitializer(
    private val initializeDatabaseAndCatalogue: suspend () -> Unit
) : AppInitializer {
    private val mutex = Mutex()

    // Accessed only while holding mutex. Cache successful completion, never failure.
    private var initialized = false

    override suspend fun ensureInitialized() {
        currentCoroutineContext().ensureActive()
        mutex.withLock {
            currentCoroutineContext().ensureActive()
            if (initialized) return@withLock

            initializeDatabaseAndCatalogue()
            currentCoroutineContext().ensureActive()
            initialized = true
        }
    }
}

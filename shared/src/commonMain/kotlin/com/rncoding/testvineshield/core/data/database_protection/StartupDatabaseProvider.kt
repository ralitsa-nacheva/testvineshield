package com.rncoding.testvineshield.core.data.database_protection

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Process-local startup ownership, not a cross-process file lock or live conversion lease.
 * Only initialize may open. DAO consumers must use requireReady and cannot trigger an early open.
 * The open callback must close partial resources if it throws before returning ownership.
 */
internal class StartupDatabaseProvider<T : Any>(
    private val openAndValidate: suspend () -> T,
    private val closeUnpublished: (T) -> Unit
) {
    private val mutex = Mutex()
    private val ready = MutableStateFlow<T?>(null)

    fun requireReady(): T = checkNotNull(ready.value) { "Database startup has not completed." }

    suspend fun initialize() {
        currentCoroutineContext().ensureActive()
        mutex.withLock {
            currentCoroutineContext().ensureActive()
            if (ready.value != null) return@withLock
            val opened = openAndValidate()
            try {
                currentCoroutineContext().ensureActive()
                ready.value = opened
            } catch (error: Throwable) {
                try { closeUnpublished(opened) } catch (_: Exception) { /* Keep original failure/cancellation. */ }
                throw error
            }
        }
    }
}

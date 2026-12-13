package com.rncoding.testvineshield.core.data.database_protection

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.CoroutineContext

/**
 * One process-owned lifetime; initialize callers only wait and never own its cancellation.
 * Failure is sticky until graph/process restart: no uncertain conversion retry in this owner.
 * Shutdown requires all graph consumers to be quiesced; raw DAOs must not survive graph teardown.
 */
internal class RetainedDatabaseProvider<T:Any>(
    context:CoroutineContext=Dispatchers.Default,
    private val lifetime:suspend ((T)->Unit)->Unit
) {
    private val owner=SupervisorJob(context[Job])
    private val scope=CoroutineScope(context+owner)
    private val mutex=Mutex()
    private val current=MutableStateFlow<T?>(null)
    private val failure=MutableStateFlow<Throwable?>(null)
    private val closed=MutableStateFlow(false)
    private val ready=CompletableDeferred<Unit>()
    private var started=false // mutex-owned

    fun requireReady():T {
        check(!closed.value && owner.isActive) { "Database owner is closed." }
        failure.value?.let { throw it }
        return checkNotNull(current.value) { "Database startup has not completed." }
    }
    suspend fun initialize() {
        currentCoroutineContext().ensureActive()
        mutex.withLock {
            check(!closed.value && owner.isActive) { "Database owner is closed." }
            if(!started) {
                started=true
                val job=scope.launch {
                    try {
                        lifetime { value ->
                            coroutineContext.ensureActive()
                            check(!closed.value && current.compareAndSet(null,value)) { "Invalid database publication." }
                            ready.complete(Unit)
                        }
                        error("Database lifetime ended unexpectedly.")
                    } catch(error:Throwable) {
                        failure.compareAndSet(null,error)
                        ready.completeExceptionally(error)
                    } finally { current.value=null }
                }
                // Also covers cancellation before the launch body starts.
                job.invokeOnCompletion { error ->
                    if(!ready.isCompleted) ready.completeExceptionally(error ?: IllegalStateException("Database owner ended."))
                }
            }
        }
        ready.await()
        currentCoroutineContext().ensureActive()
        requireReady()
    }
    fun requestClose() {
        closed.value=true
        current.value=null
        owner.cancel()
    }
    suspend fun closeAndJoin() { requestClose();owner.join() }
}

package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow

/** A capability valid only within the owning protection scope. Do not retain raw DAOs beyond it. */
internal class ProtectedDatabaseHandle<T : Any> internal constructor(value:T) {
    private val current=MutableStateFlow<T?>(value)
    fun requireOpen():T=checkNotNull(current.value) { "Protected database scope has ended." }
    internal fun expire() { current.value=null }
}

/** Secret-free outcome; there is no fallback opening or reset action. */
internal class ProtectedDatabaseNotReady(val outcome:DatabaseProtectionOutcome) :
    IllegalStateException("Protected database startup did not complete.")

/**
 * Retains the native exclusion/journal session for the entire Room lifetime. The caller must
 * exclude any pre-existing ordinary Room pools before entering. Unbound to application DI.
 * open must close partial resources on failure; close must close the pool before its driver.
 */
internal class ScopedProtectedDatabase<T : Any>(
    private val exclusive:DatabaseProtectionExclusiveAccess,
    private val open:suspend(OwnedDatabaseKey)->T,
    private val close:(T)->Unit
) {
    suspend fun <R> withDatabase(block:suspend(ProtectedDatabaseHandle<T>)->R):R =
        exclusive.withSession { session ->
            val outcome=DatabaseProtectionCoordinator(exclusive).advance(session)
            if(outcome !is DatabaseProtectionOutcome.VerifiedActive) throw ProtectedDatabaseNotReady(outcome)
            currentCoroutineContext().ensureActive()
            val loaded=session.keys.load()
            if(loaded !is DatabaseKeyLoadResult.Available)
                throw ProtectedDatabaseNotReady(DatabaseProtectionOutcome.Stopped(BootstrapStop.KeyUnavailable))
            // Revalidate using the reloaded persisted key; never generate or assume a key here.
            val resource=try {
                check(session.verifyActive(loaded.key)) { "Protected database revalidation failed." }
                currentCoroutineContext().ensureActive()
                if(!session.cleanupVerified(loaded.key)) throw ProtectedDatabaseNotReady(
                    DatabaseProtectionOutcome.Stopped(BootstrapStop.CleanupNotConfirmed))
                currentCoroutineContext().ensureActive()
                open(loaded.key)
            } finally { loaded.key.close() }
            val handle=ProtectedDatabaseHandle(resource)
            var failure:Throwable?=null
            try {
                currentCoroutineContext().ensureActive()
                block(handle)
            } catch(error:Throwable) { failure=error;throw error }
            finally {
                handle.expire()
                try { close(resource) } catch(error:Throwable) {
                    if(failure==null) throw error else failure.addSuppressed(error)
                }
            }
        }
}

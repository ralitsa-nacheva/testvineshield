package com.rncoding.testvineshield.core.data.startup

import kotlinx.coroutines.*
import kotlin.test.*

class DeferredInitializationTest {
    @Test fun constructionDoesNotResolveDatabaseDependencies() = runBlocking {
        var resolved = 0
        val initializer = DefaultAppInitializer { resolved++ }
        assertEquals(0, resolved)
        initializer.ensureInitialized(); initializer.ensureInitialized()
        assertEquals(1, resolved)
    }
    @Test fun concurrentForegroundAndWorkerCallersShareOneInitialization() = runBlocking {
        val release = CompletableDeferred<Unit>()
        var resolved = 0
        val initializer = DefaultAppInitializer { resolved++; release.await() }
        val callers = List(20) { async(start = CoroutineStart.UNDISPATCHED) { initializer.ensureInitialized() } }
        assertEquals(1, resolved); assertTrue(callers.none { it.isCompleted })
        release.complete(Unit); callers.awaitAll(); assertEquals(1, resolved)
    }
    @Test fun failedDependencyResolutionCanBeRetried() = runBlocking {
        var attempts = 0
        val initializer = DefaultAppInitializer { if (++attempts == 1) error("Unavailable") }
        assertFailsWith<IllegalStateException> { initializer.ensureInitialized() }
        initializer.ensureInitialized(); initializer.ensureInitialized(); assertEquals(2, attempts)
    }
    @Test fun cancelledInitializerDoesNotCacheReadiness() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        var attempts = 0
        val initializer = DefaultAppInitializer { if (++attempts == 1) { entered.complete(Unit); awaitCancellation() } }
        val first = launch { initializer.ensureInitialized() }; entered.await(); first.cancelAndJoin()
        initializer.ensureInitialized(); assertEquals(2, attempts)
    }
    @Test fun cancelledWaiterDoesNotCancelTheInitializingCaller() = runBlocking {
        val release = CompletableDeferred<Unit>()
        var attempts = 0
        val initializer = DefaultAppInitializer { attempts++; release.await() }
        val first = async(start = CoroutineStart.UNDISPATCHED) { initializer.ensureInitialized() }
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) { initializer.ensureInitialized() }
        waiter.cancelAndJoin(); assertFalse(first.isCompleted)
        release.complete(Unit); first.await(); initializer.ensureInitialized(); assertEquals(1, attempts)
    }
    @Test fun cancelledCallerDoesNotResolveDependencies() = runBlocking {
        var attempts = 0
        val initializer = DefaultAppInitializer { attempts++ }
        val caller = launch(start = CoroutineStart.LAZY) { initializer.ensureInitialized() }
        caller.cancel(); caller.join(); assertEquals(0, attempts)
    }
}

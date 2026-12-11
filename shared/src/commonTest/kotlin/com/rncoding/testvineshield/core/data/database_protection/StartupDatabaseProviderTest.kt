package com.rncoding.testvineshield.core.data.database_protection

import kotlinx.coroutines.*
import kotlin.test.*

class StartupDatabaseProviderTest {
    @Test fun lookupBeforeStartupDoesNotOpenAnything(): Unit = runBlocking {
        var opens=0
        val provider=StartupDatabaseProvider({ opens++;Any() },{})
        assertFailsWith<IllegalStateException> { provider.requireReady() }
        assertEquals(0,opens)
        provider.initialize(); assertNotNull(provider.requireReady());assertEquals(1,opens)
    }
    @Test fun concurrentForegroundAndWorkerStartupOpenOnce(): Unit = runBlocking {
        var opens=0
        val release=CompletableDeferred<Unit>();val database=Any()
        val provider=StartupDatabaseProvider({ opens++;release.await();database },{})
        val callers=List(20) { async(start=CoroutineStart.UNDISPATCHED) { provider.initialize() } }
        assertEquals(1,opens);assertFailsWith<IllegalStateException> { provider.requireReady() }
        release.complete(Unit);callers.awaitAll();assertSame(database,provider.requireReady());assertEquals(1,opens)
    }
    @Test fun validationFailureIsNotPublishedAndCanBeRetried(): Unit = runBlocking {
        var attempts=0
        val database=Any()
        val provider=StartupDatabaseProvider({ if(++attempts==1) error("Validation failed");database },{})
        assertFailsWith<IllegalStateException> { provider.initialize() }
        assertFailsWith<IllegalStateException> { provider.requireReady() }
        provider.initialize();provider.initialize();assertEquals(2,attempts);assertSame(database,provider.requireReady())
    }
    @Test fun cancellationAfterOwnershipTransferClosesUnpublishedDatabase(): Unit = runBlocking {
        var closes=0;var attempts=0;val first=Any();val next=Any()
        val provider=StartupDatabaseProvider({
            if(++attempts==1) { currentCoroutineContext().cancel();first } else next
        },{ assertSame(first,it);closes++ })
        val caller=async { provider.initialize() }
        assertFailsWith<CancellationException> { caller.await() }
        assertEquals(1,closes);assertFailsWith<IllegalStateException> { provider.requireReady() }
        provider.initialize();assertSame(next,provider.requireReady())
    }
    @Test fun waitingCancellationDoesNotCloseActiveInitialization(): Unit = runBlocking {
        val release=CompletableDeferred<Unit>();var closes=0;var opens=0
        val provider=StartupDatabaseProvider({ opens++;release.await();Any() },{ closes++ })
        val first=async(start=CoroutineStart.UNDISPATCHED) { provider.initialize() }
        val waiter=launch(start=CoroutineStart.UNDISPATCHED) { provider.initialize() }
        waiter.cancelAndJoin();assertFalse(first.isCompleted);assertEquals(0,closes)
        release.complete(Unit);first.await();assertNotNull(provider.requireReady());assertEquals(1,opens)
    }
    @Test fun initializationExceptionReleasesGateWithoutReadiness(): Unit = runBlocking {
        val entered=CompletableDeferred<Unit>();var attempts=0
        val provider=StartupDatabaseProvider({ if(++attempts==1) { entered.complete(Unit);awaitCancellation() };Any() },{})
        val first=launch { provider.initialize() };entered.await();first.cancelAndJoin()
        assertFailsWith<IllegalStateException> { provider.requireReady() }
        provider.initialize();assertNotNull(provider.requireReady());assertEquals(2,attempts)
    }
    @Test fun publishedDatabaseIsRetainedAcrossRepeatedInitialization(): Unit = runBlocking {
        var opens=0;var closes=0
        val provider=StartupDatabaseProvider({ opens++;Any() },{ closes++ })
        provider.initialize();val database=provider.requireReady();provider.initialize()
        assertSame(database,provider.requireReady());assertEquals(1,opens);assertEquals(0,closes)
    }
    @Test fun cleanupFailureDoesNotReplaceCancellation(): Unit = runBlocking {
        var closes=0
        val provider=StartupDatabaseProvider({ currentCoroutineContext().cancel();Any() },{ closes++;error("Close failed") })
        val caller=async { provider.initialize() }
        assertFailsWith<CancellationException> { caller.await() }
        assertEquals(1,closes);assertFailsWith<IllegalStateException> { provider.requireReady() }
    }
}

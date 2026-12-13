package com.rncoding.testvineshield.core.data.database_protection

import kotlinx.coroutines.*
import kotlin.test.*

class RetainedDatabaseProviderTest {
    private class Fixture {
        var opens=0;var closes=0
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val database=Any()
        val provider=RetainedDatabaseProvider<Any>(Dispatchers.Unconfined) { publish ->
            opens++;entered.complete(Unit)
            try { release.await();publish(database);awaitCancellation() } finally { closes++ }
        }
    }
    @Test fun requireReadyCannotOpenEarly():Unit=runBlocking {
        val f=Fixture();try { assertFailsWith<IllegalStateException> { f.provider.requireReady() };assertEquals(0,f.opens) }
        finally { f.provider.closeAndJoin() }
    }
    @Test fun concurrentUiAndWorkerInitializationShareOnePool():Unit=runBlocking {
        val f=Fixture()
        try {
            val a=async { f.provider.initialize() };val b=async { f.provider.initialize() }
            f.entered.await();assertEquals(1,f.opens);f.release.complete(Unit);a.await();b.await()
            assertSame(f.database,f.provider.requireReady());assertEquals(0,f.closes)
        } finally { f.provider.closeAndJoin() }
        assertEquals(1,f.closes)
    }
    @Test fun cancelledWaiterDoesNotCloseSharedOwner():Unit=runBlocking {
        val f=Fixture()
        try {
            val a=launch { f.provider.initialize() };f.entered.await();a.cancelAndJoin()
            assertEquals(0,f.closes);f.release.complete(Unit);f.provider.initialize()
            assertSame(f.database,f.provider.requireReady());assertEquals(1,f.opens)
        } finally { f.provider.closeAndJoin() }
    }
    @Test fun startupFailureIsStickyAndDoesNotRetryConversion():Unit=runBlocking {
        var opens=0;val original=IllegalStateException("preserving stop")
        val provider=RetainedDatabaseProvider<Any>(Dispatchers.Unconfined) { opens++;throw original }
        try {
            repeat(2) {
                val failure=assertFailsWith<IllegalStateException> { provider.initialize() }
                assertEquals(original.message,failure.message)
                // JVM coroutine stack-trace recovery may copy the exception at await().
                // The original must still be retained, directly or in the causal chain.
                assertTrue(generateSequence<Throwable>(failure) { it.cause }.take(8).any { it===original })
            }
            assertEquals(1,opens);assertSame(original,assertFailsWith<IllegalStateException> { provider.requireReady() })
        } finally { provider.closeAndJoin() }
    }
    @Test fun shutdownBeforeInitializeNeverStartsOwner():Unit=runBlocking {
        val f=Fixture();f.provider.closeAndJoin()
        assertFailsWith<IllegalStateException> { f.provider.initialize() };assertEquals(0,f.opens)
    }
    @Test fun shutdownInvalidatesAccessAndWaitsForPoolClose():Unit=runBlocking {
        val f=Fixture();f.release.complete(Unit);f.provider.initialize()
        f.provider.requestClose();assertFailsWith<IllegalStateException> { f.provider.requireReady() }
        f.provider.closeAndJoin();assertEquals(1,f.closes)
    }
    @Test fun shutdownWhileOpeningUnblocksWaiterAndClosesPartialLifetime():Unit=runBlocking {
        val f=Fixture();val result=async { runCatching { f.provider.initialize() } }
        f.entered.await();f.provider.closeAndJoin();assertTrue(result.await().isFailure);assertEquals(1,f.closes)
    }
    @Test fun endedLifetimeCannotLeavePublishedDatabaseReady():Unit=runBlocking {
        val provider=RetainedDatabaseProvider<Any>(Dispatchers.Unconfined) { publish -> publish(Any()) }
        try { assertFailsWith<IllegalStateException> { provider.initialize() };assertFailsWith<IllegalStateException> { provider.requireReady() } }
        finally { provider.closeAndJoin() }
    }
    @Test fun duplicatePublicationClosesOwnerInsteadOfReplacingPool():Unit=runBlocking {
        var closed=0
        val provider=RetainedDatabaseProvider<Any>(Dispatchers.Unconfined) { publish ->
            try { publish(Any());publish(Any()) } finally { closed++ }
        }
        try { assertFailsWith<IllegalStateException> { provider.initialize() };assertEquals(1,closed) }
        finally { provider.closeAndJoin() }
    }
}

package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.test.*

class ScopedProtectedDatabaseTest {
    private class Fixture {
        val events=mutableListOf<String>();val keys=mutableListOf<OwnedDatabaseKey>()
        var cleanupAllowed=true
        var verifies=0;var loads=0;var secondMissing=false;var secondInvalid=false
        var unknown=false;var openFailure:Throwable?=null;var closeFailure:Throwable?=null
        val mutex=Mutex()
        val session=object:DatabaseProtectionSession {
            override val keys=object:DatabaseKeyRepository {
                override suspend fun load():DatabaseKeyLoadResult {
                    loads++;if(secondMissing && loads==2) return DatabaseKeyLoadResult.Missing
                    return OwnedDatabaseKey(ByteArray(32){7}).also { this@Fixture.keys.add(it) }.let { DatabaseKeyLoadResult.Available(it) }
                }
                override suspend fun createCandidate():DatabaseKeyCreationResult=error("Must not generate")
            }
            override suspend fun inspect()=DatabaseBootstrapInventory(
                DatabaseFileState(DatabaseFileKind.Missing),DatabaseFileState(DatabaseFileKind.Opaque),
                DatabaseFileState(DatabaseFileKind.Missing),DatabaseKeyPresence.Available,
                ProtectionJournal.Record(ProtectionSource.Fresh,ProtectionPhase.Active),
                unrecognizedFiles=if(unknown)setOf("vineshield.unknown")else emptySet())
            override suspend fun cleanupVerified(key:OwnedDatabaseKey):Boolean=cleanupAllowed
            override suspend fun verifyActive(key:OwnedDatabaseKey):Boolean { verifies++;events.add("verify");return !(secondInvalid && verifies==2) }
            override fun commit(expected:ProtectionJournal.Record?,next:ProtectionJournal.Record):JournalCommit=error("Must not commit")
            override suspend fun validatePlaintext():Boolean=error("Must not validate source")
            override suspend fun buildCandidate(source:ProtectionSource,key:OwnedDatabaseKey)=error("Must not build")
            override suspend fun verifyCopy(source:ProtectionSource,key:OwnedDatabaseKey):Boolean=error("Must not copy")
            override suspend fun migrateAndVerify(source:ProtectionSource,key:OwnedDatabaseKey):Boolean=error("Must not migrate")
        }
        val access=object:DatabaseProtectionExclusiveAccess {
            override suspend fun <T> withSession(block:suspend(DatabaseProtectionSession)->T):T=mutex.withLock {
                events.add("lock");try { block(session) } finally { events.add("unlock") }
            }
        }
        val lifecycle=ScopedProtectedDatabase(access,open={ key ->
            key.withBytes { assertEquals(32,it.size) };events.add("open");openFailure?.let { throw it };Any()
        },close={ events.add("close");closeFailure?.let { throw it } })
        fun assertKeysClosed() { keys.forEach { key -> assertFailsWith<IllegalStateException> { key.withBytes {} } } }
    }
    @Test fun poolRemainsInsideLockAndKeysCloseBeforeUse():Unit=runBlocking {
        val f=Fixture()
        assertEquals(42,f.lifecycle.withDatabase { h -> h.requireOpen();f.assertKeysClosed();f.events.add("use");42 })
        assertEquals(listOf("lock","verify","verify","open","use","close","unlock"),f.events)
    }
    @Test fun recoveryNeverOpensOrInvokesConsumer():Unit=runBlocking {
        val f=Fixture();f.unknown=true
        val e=assertFailsWith<ProtectedDatabaseNotReady> { f.lifecycle.withDatabase { error("Must not use") } }
        assertEquals(DatabaseProtectionOutcome.Recovery(DatabaseRecoveryReason.UnrecognizedFiles),e.outcome)
        assertEquals(listOf("lock","unlock"),f.events)
    }
    @Test fun persistedKeyDisappearingNeverOpens():Unit=runBlocking {
        val f=Fixture();f.secondMissing=true
        assertFailsWith<ProtectedDatabaseNotReady> { f.lifecycle.withDatabase {} }
        assertFalse("open" in f.events);f.assertKeysClosed()
    }
    @Test fun failedSecondVerificationNeverOpens():Unit=runBlocking {
        val f=Fixture();f.secondInvalid=true
        assertFailsWith<IllegalStateException> { f.lifecycle.withDatabase {} }
        assertFalse("open" in f.events);f.assertKeysClosed()
    }
    @Test fun openFailureClosesKeyAndReleasesExclusion():Unit=runBlocking {
        val f=Fixture();val original=IllegalStateException("open failure");f.openFailure=original
        assertSame(original,assertFailsWith<IllegalStateException> { f.lifecycle.withDatabase {} })
        assertEquals("unlock",f.events.last());assertFalse("close" in f.events);f.assertKeysClosed()
    }
    @Test fun retainedHandleExpiresAfterScope():Unit=runBlocking {
        val f=Fixture();val handle=f.lifecycle.withDatabase { it }
        assertFailsWith<IllegalStateException> { handle.requireOpen() }
    }
    @Test fun cancellationClosesBeforeUnlock():Unit=runBlocking {
        val f=Fixture();val entered=CompletableDeferred<Unit>()
        val job=launch { f.lifecycle.withDatabase { entered.complete(Unit);awaitCancellation() } }
        entered.await();job.cancelAndJoin()
        assertEquals(listOf("close","unlock"),f.events.takeLast(2));f.assertKeysClosed()
    }
    @Test fun cleanupFailureDoesNotReplaceConsumerFailure():Unit=runBlocking {
        val f=Fixture();val original=IllegalArgumentException("consumer");val cleanup=IllegalStateException("close");f.closeFailure=cleanup
        assertSame(original,assertFailsWith<IllegalArgumentException> { f.lifecycle.withDatabase { throw original } })
        assertTrue(original.suppressedExceptions.contains(cleanup));assertEquals("unlock",f.events.last())
    }
    @Test fun secondOwnerCannotOpenBeforeFirstPoolCloses():Unit=runBlocking {
        val f=Fixture();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();val second=CompletableDeferred<Unit>()
        val a=launch { f.lifecycle.withDatabase { entered.complete(Unit);release.await() } };entered.await()
        val b=launch(start=CoroutineStart.UNDISPATCHED) { f.lifecycle.withDatabase { second.complete(Unit) } }
        assertFalse(second.isCompleted);assertEquals(1,f.events.count { it=="open" })
        release.complete(Unit);a.join();b.join();assertEquals(2,f.events.count { it=="close" })
        assertEquals(2,f.events.count { it=="unlock" })
    }

    @Test fun failedCleanupCannotPublishOrOpenPool():Unit=runBlocking {
        val f=Fixture();f.cleanupAllowed=false
        val failure=assertFailsWith<ProtectedDatabaseNotReady> { f.lifecycle.withDatabase {} }
        assertEquals(DatabaseProtectionOutcome.Stopped(BootstrapStop.CleanupNotConfirmed),failure.outcome)
        assertFalse("open" in f.events);assertEquals("unlock",f.events.last());f.assertKeysClosed()
    }
}

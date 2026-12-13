package com.rncoding.testvineshield.core.data.database_protection
import kotlinx.coroutines.*
import kotlin.test.*
class ProtectionRootGateTest {
    @Test fun independentRootsDoNotBlockLongLivedApplicationOwner():Unit=runBlocking {
        val gate=ProtectionRootGate();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val a=launch { gate.withRoot("app") { entered.complete(Unit);release.await() } };entered.await()
        assertEquals(42,gate.withRoot("fixture") { 42 });release.complete(Unit);a.join()
    }
    @Test fun sameRootStaysExclusive():Unit=runBlocking {
        val gate=ProtectionRootGate();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var second=false
        val a=launch { gate.withRoot("app") { entered.complete(Unit);release.await() } };entered.await()
        val b=launch(start=CoroutineStart.UNDISPATCHED) { gate.withRoot("app") { second=true } }
        assertFalse(second);release.complete(Unit);a.join();b.join();assertTrue(second)
    }
    @Test fun cancelledWaiterCannotRemoveActiveRootOwner():Unit=runBlocking {
        val gate=ProtectionRootGate();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var third=false
        val a=launch { gate.withRoot("app") { entered.complete(Unit);release.await() } };entered.await()
        val b=launch(start=CoroutineStart.UNDISPATCHED) { gate.withRoot("app") { error("Must not enter") } };b.cancelAndJoin()
        val c=launch(start=CoroutineStart.UNDISPATCHED) { gate.withRoot("app") { third=true } };assertFalse(third)
        release.complete(Unit);a.join();c.join();assertTrue(third);assertEquals(1,gate.withRoot("app") { 1 })
    }
}

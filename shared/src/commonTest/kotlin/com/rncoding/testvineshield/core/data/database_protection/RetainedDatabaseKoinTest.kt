package com.rncoding.testvineshield.core.data.database_protection
import kotlinx.coroutines.*
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.koin.dsl.onClose
import kotlin.test.*
class RetainedDatabaseKoinTest {
    @Test fun graphShutdownRequestsOwnerClose():Unit=runBlocking {
        var opens=0;var closes=0
        val graph=koinApplication { modules(module {
            single<RetainedDatabaseProvider<Any>> {
                RetainedDatabaseProvider(Dispatchers.Unconfined) { publish ->
                    opens++;try { publish(Any());awaitCancellation() } finally { closes++ }
                }
            } onClose { it?.requestClose() }
        }) }
        val provider=graph.koin.get<RetainedDatabaseProvider<Any>>()
        try {
            assertEquals(0,opens);assertFailsWith<IllegalStateException> { provider.requireReady() }
            provider.initialize();assertEquals(1,opens)
        } finally { graph.close();provider.closeAndJoin() }
        assertEquals(1,closes);assertFailsWith<IllegalStateException> { provider.requireReady() }
    }
    @Test fun unusedGraphShutdownDoesNotInitializeDatabase():Unit=runBlocking {
        var created=0
        val graph=koinApplication { modules(module {
            single<RetainedDatabaseProvider<Any>> {
                created++;RetainedDatabaseProvider(Dispatchers.Unconfined) { error("Must not open") }
            } onClose { it?.requestClose() }
        }) }
        graph.close();assertEquals(0,created)
    }
}

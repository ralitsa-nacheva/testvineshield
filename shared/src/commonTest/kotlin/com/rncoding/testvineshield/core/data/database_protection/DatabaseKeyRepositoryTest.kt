package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.test.*

class DatabaseKeyRepositoryTest {
    private fun bytes(seed: Int = 1) = ByteArray(32) { (it + seed).toByte() }
    private class Store : DatabaseKeyStore {
        var saved: ByteArray? = null
        var unavailable = false
        var readFailure: Exception? = null
        var readOverride: (suspend () -> StoredDatabaseKey)? = null
        var writeOverride: (suspend (ByteArray) -> DatabaseKeyWrite)? = null
        var writes = 0
        val returned = mutableListOf<ByteArray>()
        val writeLock = Mutex()
        override suspend fun read(): StoredDatabaseKey {
            readFailure?.let { throw it }
            readOverride?.let { return it() }
            if (unavailable) return StoredDatabaseKey.Unavailable
            return saved?.copyOf()?.let { returned.add(it); StoredDatabaseKey.Present(it) } ?: StoredDatabaseKey.Missing
        }
        override suspend fun createOnly(bytes: ByteArray): DatabaseKeyWrite {
            writes++
            writeOverride?.let { return it(bytes) }
            return writeLock.withLock {
                if (saved != null) DatabaseKeyWrite.AlreadyExists
                else { saved = bytes.copyOf(); DatabaseKeyWrite.Stored }
            }
        }
    }

    @Test fun missingReadNeverGeneratesOrWrites(): Unit = runBlocking {
        val s = Store(); var randomCalls = 0
        val r = DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { randomCalls++; bytes() })
        assertEquals(DatabaseKeyLoadResult.Missing, r.load()); assertEquals(0, randomCalls); assertEquals(0, s.writes)
    }
    @Test fun unavailableReadBlocksGeneration(): Unit = runBlocking {
        val s = Store().apply { unavailable = true }
        val r = DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { error("Must not generate") })
        assertEquals(DatabaseKeyLoadResult.Unavailable, r.load())
        assertEquals(DatabaseKeyCreationResult.Unavailable, r.createCandidate()); assertEquals(0, s.writes)
    }
    @Test fun readExceptionIsNotMissing(): Unit = runBlocking {
        val s = Store().apply { readFailure = IllegalStateException("injected") }
        val r = DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { error("Must not generate") })
        assertEquals(DatabaseKeyLoadResult.Unavailable, r.load()); assertEquals(DatabaseKeyCreationResult.Unavailable, r.createCandidate())
    }
    @Test fun malformedStoredKeyIsPreservedAndReadBufferWiped(): Unit = runBlocking {
        val s = Store().apply { saved = byteArrayOf(7) }
        val r = DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { error("Must not generate") })
        assertEquals(DatabaseKeyLoadResult.Unavailable, r.load()); assertEquals(DatabaseKeyCreationResult.Unavailable, r.createCandidate())
        assertContentEquals(byteArrayOf(7), s.saved); assertTrue(s.returned.all { b -> b.all { it == 0.toByte() } }); assertEquals(0, s.writes)
    }
    @Test fun explicitCreateRequiresReadbackAndWipesRandomBuffer(): Unit = runBlocking {
        val original = bytes(); val expected = original.copyOf(); val s = Store()
        val r = DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { original })
        val created = assertIs<DatabaseKeyCreationResult.Created>(r.createCandidate())
        created.key.use { it.withBytes { value -> assertContentEquals(expected, value) } }
        assertTrue(original.all { it == 0.toByte() }); assertContentEquals(expected, s.saved)
        assertTrue(s.returned.all { b -> b.all { it == 0.toByte() } })
    }
    @Test fun existingKeyNeverOverwritesOrGenerates(): Unit = runBlocking {
        val original = bytes(); val s = Store().apply { saved = original.copyOf() }
        val r = DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { error("Must not generate") })
        assertEquals(DatabaseKeyCreationResult.AlreadyExists, r.createCandidate()); assertEquals(0, s.writes); assertContentEquals(original, s.saved)
    }
    @Test fun unconfirmedWriteDoesNotReturnUsableKeyOrRetry(): Unit = runBlocking {
        val candidate = bytes(); val s = Store().apply { writeOverride = { saved = it.copyOf(); DatabaseKeyWrite.Uncertain } }
        val r = DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { candidate })
        assertEquals(DatabaseKeyCreationResult.Uncertain, r.createCandidate()); assertEquals(1, s.writes); assertTrue(candidate.all { it == 0.toByte() })
        assertEquals(DatabaseKeyCreationResult.AlreadyExists, r.createCandidate()); assertEquals(1, s.writes)
    }
    @Test fun mismatchedReadbackReturnsUncertain(): Unit = runBlocking {
        val s = Store().apply { writeOverride = { saved = bytes(9); DatabaseKeyWrite.Stored } }
        val r = DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { bytes() })
        assertEquals(DatabaseKeyCreationResult.Uncertain, r.createCandidate()); assertContentEquals(bytes(9), s.saved)
    }
    @Test fun missingReadbackReturnsUncertain(): Unit = runBlocking {
        val s = Store().apply { writeOverride = { DatabaseKeyWrite.Stored } }
        assertEquals(DatabaseKeyCreationResult.Uncertain, DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { bytes() }).createCandidate())
    }
    @Test fun writeExceptionIsUncertainAndCandidateWiped(): Unit = runBlocking {
        val candidate = bytes(); val s = Store().apply { writeOverride = { throw IllegalStateException("injected") } }
        assertEquals(DatabaseKeyCreationResult.Uncertain, DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { candidate }).createCandidate())
        assertTrue(candidate.all { it == 0.toByte() }); assertEquals(1, s.writes)
    }
    @Test fun invalidRandomOrRandomFailureNeverWrites(): Unit = runBlocking {
        for (invalid in listOf(byteArrayOf(1), ByteArray(32))) {
            val s = Store(); assertEquals(DatabaseKeyCreationResult.Unavailable, DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { invalid }).createCandidate())
            assertEquals(0, s.writes); assertTrue(invalid.all { it == 0.toByte() })
        }
        val s = Store(); assertEquals(DatabaseKeyCreationResult.Unavailable, DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { error("random unavailable") }).createCandidate()); assertEquals(0, s.writes)
    }
    @Test fun racingRepositoriesKeepOneCanonicalKey(): Unit = runBlocking {
        val s = Store(); val bothRead = CompletableDeferred<Unit>(); var reads = 0
        s.readOverride = {
            if (reads++ < 2) { if (reads == 2) bothRead.complete(Unit); bothRead.await(); StoredDatabaseKey.Missing }
            else s.saved!!.copyOf().let { s.returned.add(it); StoredDatabaseKey.Present(it) }
        }
        val first = DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { bytes(1) })
        val second = DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { bytes(9) })
        val results = withTimeout(5_000) { awaitAll(async { first.createCandidate() }, async { second.createCandidate() }) }
        assertEquals(1, results.count { it is DatabaseKeyCreationResult.Created }); assertEquals(1, results.count { it == DatabaseKeyCreationResult.AlreadyExists })
        results.filterIsInstance<DatabaseKeyCreationResult.Created>().single().key.use { key -> key.withBytes { assertContentEquals(s.saved, it) } }
    }
    @Test fun cancellationBeforeReadPropagatesWithoutWrite(): Unit = runBlocking {
        val s = Store().apply { readFailure = CancellationException("injected", null) }
        val r = DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { error("Must not generate") })
        assertFailsWith<CancellationException> { r.load() }; assertFailsWith<CancellationException> { r.createCandidate() }; assertEquals(0, s.writes)
    }
    @Test fun cancellationAfterWritePreservesRecordAndWipesCandidate(): Unit = runBlocking {
        val candidate = bytes(); val expected = candidate.copyOf()
        val s = Store().apply { writeOverride = { saved = it.copyOf(); throw CancellationException("injected after commit", null) } }
        val r = DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { candidate })
        assertFailsWith<CancellationException> { r.createCandidate() }; assertContentEquals(expected, s.saved); assertTrue(candidate.all { it == 0.toByte() })
        assertIs<DatabaseKeyLoadResult.Available>(r.load()).key.close()
    }
    @Test fun keyCopiesAreWipedOnSuccessFailureAndClose(): Unit = runBlocking {
        val s = Store().apply { saved = bytes() }; val r = DatabaseKeyRepositoryImpl(s, DatabaseKeyRandom { error("unused") })
        val key = assertIs<DatabaseKeyLoadResult.Available>(r.load()).key
        lateinit var copy: ByteArray
        key.withBytes { copy = it; assertContentEquals(bytes(), it) }; assertTrue(copy.all { it == 0.toByte() })
        assertFailsWith<IllegalStateException> { key.withBytes { copy = it; error("consumer failed") } }; assertTrue(copy.all { it == 0.toByte() })
        assertEquals("OwnedDatabaseKey([REDACTED])", key.toString()); key.close(); key.close()
        assertFailsWith<IllegalStateException> { key.withBytes { } }; assertContentEquals(bytes(), s.saved)
    }
}

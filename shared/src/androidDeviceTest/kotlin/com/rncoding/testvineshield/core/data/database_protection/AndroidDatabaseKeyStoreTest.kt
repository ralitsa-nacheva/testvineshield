package com.rncoding.testvineshield.core.data.database_protection

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.security.AndroidKeystoreKeyProvider
import com.rncoding.testvineshield.core.data.security.AndroidSecureStorage
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.util.UUID
import kotlin.test.*

/** Every path/alias/preference is randomly named for this test; no app DB/session key is used. */
@RunWith(AndroidJUnit4::class)
class AndroidDatabaseKeyStoreTest {
    private lateinit var context: Context
    private lateinit var root: File
    private lateinit var alias: String
    private lateinit var session: String
    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun bytes(seed: Int = 1) = ByteArray(32) { (it + seed).toByte() }
    private fun store() = AndroidDatabaseKeyStore(root, alias)
    private fun file() = File(root, "installation-key.bin")
    @Before fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        root = File(context.noBackupFilesDir, "p06b-tests-$id")
        alias = "p06b-tests-$id"; session = "p06b-session-$id"
    }
    @After fun cleanup() {
        root.deleteRecursively(); keys().deleteEntry(alias); keys().deleteEntry(session)
        context.deleteSharedPreferences(session)
    }
    @Test fun missingReadDoesNotCreateDirectoryOrWrappingKey(): Unit = runBlocking {
        assertEquals(StoredDatabaseKey.Missing, store().read())
        assertFalse(root.exists()); assertFalse(keys().containsAlias(alias))
    }
    @Test fun keystoreRoundTripAndCreateOnlyPreserveFirstEnvelope(): Unit = runBlocking {
        assertEquals(DatabaseKeyWrite.Stored, store().createOnly(bytes()))
        val envelope = file().readBytes(); assertEquals(64, envelope.size)
        assertFalse(envelope.asList().windowed(32).any { it == bytes().asList() })
        assertEquals(DatabaseKeyWrite.AlreadyExists, store().createOnly(bytes(9)))
        assertContentEquals(envelope, file().readBytes())
        val loaded = assertIs<StoredDatabaseKey.Present>(store().read())
        try { assertContentEquals(bytes(), loaded.bytes) } finally { loaded.bytes.fill(0) }
    }
    @Test fun missingWrappingKeyNeverRegeneratesOrReplacesEnvelope(): Unit = runBlocking {
        assertEquals(DatabaseKeyWrite.Stored, store().createOnly(bytes())); val envelope = file().readBytes()
        keys().deleteEntry(alias)
        assertEquals(StoredDatabaseKey.Unavailable, store().read())
        assertEquals(DatabaseKeyWrite.Unavailable, store().createOnly(bytes(9)))
        assertFalse(keys().containsAlias(alias)); assertContentEquals(envelope, file().readBytes())
    }
    @Test fun partialFileIsPreservedWithoutGeneratingKey(): Unit = runBlocking {
        check(root.mkdirs()); file().writeBytes(byteArrayOf(1, 2))
        assertEquals(StoredDatabaseKey.Unavailable, store().read())
        assertEquals(DatabaseKeyWrite.Unavailable, store().createOnly(bytes()))
        assertContentEquals(byteArrayOf(1, 2), file().readBytes()); assertFalse(keys().containsAlias(alias))
    }
    @Test fun orphanWrappingKeyBlocksFreshGeneration(): Unit = runBlocking {
        assertEquals(DatabaseKeyWrite.Stored, store().createOnly(bytes())); check(file().delete())
        assertEquals(StoredDatabaseKey.Unavailable, store().read())
        assertEquals(DatabaseKeyWrite.Unavailable, store().createOnly(bytes(9)))
        assertTrue(keys().containsAlias(alias)); assertFalse(file().exists())
    }
    @Test fun tamperedCiphertextIsPreservedAndCannotBeOverwritten(): Unit = runBlocking {
        assertEquals(DatabaseKeyWrite.Stored, store().createOnly(bytes()))
        val damaged = file().readBytes().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }; file().writeBytes(damaged)
        assertEquals(StoredDatabaseKey.Unavailable, store().read())
        assertEquals(DatabaseKeyWrite.Unavailable, store().createOnly(bytes(9))); assertContentEquals(damaged, file().readBytes())
    }
    @Test fun separateInstancesCreateOnlyOneKey(): Unit = runBlocking {
        val outcomes = coroutineScope { awaitAll(async { store().createOnly(bytes()) }, async { store().createOnly(bytes(9)) }) }
        assertEquals(1, outcomes.count { it == DatabaseKeyWrite.Stored }); assertEquals(1, outcomes.count { it == DatabaseKeyWrite.AlreadyExists })
        assertIs<StoredDatabaseKey.Present>(store().read()).bytes.fill(0)
    }
    @Test fun clearingSessionStorageDoesNotEraseDatabaseKey(): Unit = runBlocking {
        assertEquals(DatabaseKeyWrite.Stored, store().createOnly(bytes())); val envelope = file().readBytes()
        val sessionStorage = AndroidSecureStorage(context.getSharedPreferences(session, Context.MODE_PRIVATE), AndroidKeystoreKeyProvider(session))
        sessionStorage.save("session", "synthetic-session"); sessionStorage.clear()
        assertContentEquals(envelope, file().readBytes())
        val loaded = assertIs<StoredDatabaseKey.Present>(store().read())
        try { assertContentEquals(bytes(), loaded.bytes) } finally { loaded.bytes.fill(0) }
    }
}

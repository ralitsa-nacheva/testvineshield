package com.rncoding.testvineshield.core.data.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Isolated preferences/aliases only; never reads, clears or removes production records. */
@RunWith(AndroidJUnit4::class)
class AndroidSecureStorageTest {
    private lateinit var context: Context
    private lateinit var name: String
    private lateinit var preferences: SharedPreferences
    private lateinit var alias: String

    @Before fun prepare() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        name = "r14e-test-$id"
        alias = "r14e-test-key-$id"
        preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    }

    @After fun cleanup() {
        check(preferences.edit().clear().commit())
        context.deleteSharedPreferences(name)
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
    }

    @Test fun missingEntryDoesNotGenerateKey() = runBlocking {
        val keys = MemoryKeys()
        assertNull(AndroidSecureStorage(preferences, keys).get("absent"))
        assertEquals(0, keys.creates)
    }

    @Test fun productionKeystoreRoundTripReopensAndUsesFreshIv() = runBlocking {
        val first = AndroidSecureStorage(preferences, AndroidKeystoreKeyProvider(alias))
        first.save("session", "Български 🌿 session")
        val old = preferences.getString("session", null)
        val reopened = AndroidSecureStorage(preferences, AndroidKeystoreKeyProvider(alias))
        assertEquals("Български 🌿 session", reopened.get("session"))
        reopened.save("session", "Български 🌿 session")
        assertNotEquals(old, preferences.getString("session", null))
        assertTrue(AndroidKeystoreKeyProvider(alias).find() != null)
    }

    @Test fun legacyEnvelopeCanBeReadWithoutRewrite() = runBlocking {
        val keys = MemoryKeys().apply { create() }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keys.find())
        val oldEnvelope = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipher.doFinal("legacy session".toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        check(preferences.edit().putString("session", oldEnvelope).commit())
        assertEquals("legacy session", AndroidSecureStorage(preferences, keys).get("session"))
        assertEquals(oldEnvelope, preferences.getString("session", null))
        assertEquals(1, keys.creates)
    }

    @Test fun keyLossDoesNotGenerateOrOverwriteAndExplicitDeleteAllowsFreshLoginStorage() = runBlocking {
        val keys = MemoryKeys()
        val storage = AndroidSecureStorage(preferences, keys)
        storage.save("session", "saved")
        val envelope = preferences.getString("session", null)
        keys.current = null
        assertFailsWith<IllegalStateException> { storage.get("session") }
        assertFailsWith<IllegalStateException> { storage.save("session", "replacement") }
        assertEquals(envelope, preferences.getString("session", null))
        assertEquals(1, keys.creates)
        storage.delete("session")
        storage.save("session", "authenticated again")
        assertEquals("authenticated again", storage.get("session"))
        assertEquals(2, keys.creates)
    }

    @Test fun malformedEnvelopeRemainsUntouched() = runBlocking {
        val keys = MemoryKeys()
        val storage = AndroidSecureStorage(preferences, keys)
        for (bad in listOf("bad", "a:b:c", ":", "AA==:AA==")) {
            check(preferences.edit().putString("session", bad).commit())
            assertFailsWith<IllegalArgumentException> { storage.get("session") }
            assertEquals(bad, preferences.getString("session", null))
        }
        assertEquals(0, keys.creates)
    }

    @Test fun modifiedCiphertextIsRejectedWithoutDeletingIt() = runBlocking {
        val keys = MemoryKeys()
        val storage = AndroidSecureStorage(preferences, keys)
        storage.save("session", "saved")
        val parts = preferences.getString("session", null)!!.split(':')
        val bytes = Base64.decode(parts[1], Base64.NO_WRAP)
        bytes[0] = (bytes[0].toInt() xor 1).toByte()
        val tampered = parts[0] + ":" + Base64.encodeToString(bytes, Base64.NO_WRAP)
        check(preferences.edit().putString("session", tampered).commit())
        // Android providers may wrap GCM tag failures in different security exceptions.
        assertFailsWith<java.security.GeneralSecurityException> { storage.get("session") }
        assertEquals(tampered, preferences.getString("session", null))
    }

    @Test fun allMutationCommitFailuresAreReported() = runBlocking {
        val wrapped = FailedCommits(preferences)
        val storage = AndroidSecureStorage(wrapped, MemoryKeys())
        assertFailsWith<IllegalStateException> { storage.save("session", "value") }
        assertFailsWith<IllegalStateException> { storage.delete("session") }
        assertFailsWith<IllegalStateException> { storage.clear() }
        assertEquals(3, wrapped.commitCalls)
    }

    @Test fun differentInstancesCannotRaceKeyCreation() = runBlocking {
        val keys = MemoryKeys()
        val stores = List(8) { AndroidSecureStorage(preferences, keys) }
        coroutineScope { stores.mapIndexed { i, storage -> async { storage.save("entry-$i", "value-$i") } }.awaitAll() }
        assertEquals(1, keys.creates)
        stores.forEachIndexed { i, storage -> assertEquals("value-$i", storage.get("entry-$i")) }
    }

    @Test fun deleteKeepsOtherEntriesAndClearIsScopedToPreferences() = runBlocking {
        val storage = AndroidSecureStorage(preferences, MemoryKeys())
        storage.save("one", "1")
        storage.save("two", "2")
        storage.delete("one")
        assertNull(storage.get("one"))
        assertEquals("2", storage.get("two"))
        storage.clear()
        assertTrue(preferences.all.isEmpty())
    }

    private class MemoryKeys : AndroidStorageKeyProvider {
        var current: SecretKey? = null
        var creates = 0
        override fun find() = current
        override fun create(): SecretKey {
            check(current == null)
            creates++
            return KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { current = it }
        }
    }

    private class FailedCommits(private val delegate: SharedPreferences) : SharedPreferences by delegate {
        var commitCalls = 0
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor by delegate.edit() {
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = this
            override fun remove(key: String?): SharedPreferences.Editor = this
            override fun clear(): SharedPreferences.Editor = this
            override fun commit(): Boolean { commitCalls++; return false }
            override fun apply() { error("Unconfirmed asynchronous writes must not be used.") }
        }
    }
}

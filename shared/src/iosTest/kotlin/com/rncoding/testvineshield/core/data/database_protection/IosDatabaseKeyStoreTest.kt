package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.data.security.IosSecureStorage
import kotlinx.coroutines.*
import platform.Foundation.NSUUID
import kotlin.test.*

/** Test-only randomized Keychain services. clear() below never targets the production DB service. */
class IosDatabaseKeyStoreTest {
    private fun bytes(seed: Int = 1) = ByteArray(32) { (it + seed).toByte() }
    @Test fun binaryRoundTripCreateOnlyAndSecurityAttributes(): Unit = runBlocking {
        val service = "p06b.tests.${NSUUID().UUIDString}"
        val store = IosDatabaseKeyStore(service)
        try {
            assertEquals(StoredDatabaseKey.Missing, store.read())
            assertEquals(DatabaseKeyWrite.Stored, store.createOnly(bytes()))
            assertEquals(DatabaseKeyWrite.AlreadyExists, IosDatabaseKeyStore(service).createOnly(bytes(9)))
            val loaded = assertIs<StoredDatabaseKey.Present>(IosDatabaseKeyStore(service).read())
            // read() also verifies AfterFirstUnlockThisDeviceOnly and non-synchronizing attributes.
            try { assertContentEquals(bytes(), loaded.bytes) } finally { loaded.bytes.fill(0) }
        } finally { IosSecureStorage(service).clear() }
    }
    @Test fun sessionServiceClearDoesNotEraseDatabaseKey(): Unit = runBlocking {
        val service = "p06b.tests.${NSUUID().UUIDString}"; val session = IosSecureStorage("p06b.tests.${NSUUID().UUIDString}")
        val store = IosDatabaseKeyStore(service)
        try {
            assertEquals(DatabaseKeyWrite.Stored, store.createOnly(bytes()))
            session.save("session", "synthetic"); session.clear()
            val loaded = assertIs<StoredDatabaseKey.Present>(store.read())
            try { assertContentEquals(bytes(), loaded.bytes) } finally { loaded.bytes.fill(0) }
        } finally { IosSecureStorage(service).clear(); session.clear() }
    }
    @Test fun wrongAccessibilityIsNotTreatedAsMissingOrOverwritten(): Unit = runBlocking {
        val service = "p06b.tests.${NSUUID().UUIDString}"; val legacy = IosSecureStorage(service)
        try {
            legacy.save("installation-key", "a".repeat(32)) // Default WhenUnlocked, deliberately invalid for DB policy.
            assertEquals(StoredDatabaseKey.Unavailable, IosDatabaseKeyStore(service).read())
            assertEquals(DatabaseKeyWrite.Unavailable, IosDatabaseKeyStore(service).createOnly(bytes()))
            assertEquals("a".repeat(32), legacy.get("installation-key"))
        } finally { legacy.clear() }
    }
    @Test fun racingInstancesDoNotUpdateTheWinningKey(): Unit = runBlocking {
        val service = "p06b.tests.${NSUUID().UUIDString}"
        try {
            val results = coroutineScope { awaitAll(async { IosDatabaseKeyStore(service).createOnly(bytes()) }, async { IosDatabaseKeyStore(service).createOnly(bytes(9)) }) }
            assertEquals(1, results.count { it == DatabaseKeyWrite.Stored }); assertEquals(1, results.count { it == DatabaseKeyWrite.AlreadyExists })
            assertIs<StoredDatabaseKey.Present>(IosDatabaseKeyStore(service).read()).bytes.fill(0)
        } finally { IosSecureStorage(service).clear() }
    }
}

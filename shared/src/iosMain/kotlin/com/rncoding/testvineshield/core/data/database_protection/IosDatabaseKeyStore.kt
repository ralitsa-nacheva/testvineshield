@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.DatabaseKeyRepository
import kotlinx.cinterop.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.CoreFoundation.*
import platform.Security.*

/** Not bound in app DI yet. Dedicated service cannot be cleared by session storage. */
fun createIosDatabaseKeyRepository(): DatabaseKeyRepository = DatabaseKeyRepositoryImpl(
    IosDatabaseKeyStore("com.rncoding.testvineshield.database-protection.v1"),
    DatabaseKeyRandom {
        ByteArray(32).also { bytes ->
            try { bytes.usePinned { check(SecRandomCopyBytes(kSecRandomDefault, bytes.size.convert(), it.addressOf(0)) == 0) } }
            catch (error: Exception) { bytes.fill(0); throw error }
        }
    }
)

/** Binary, non-synchronizing, ThisDeviceOnly, create-only Keychain item. Never update/delete. */
internal class IosDatabaseKeyStore(private val service: String) : DatabaseKeyStore {
    override suspend fun read(): StoredDatabaseKey = withContext(Dispatchers.Default) {
        processLock.withLock { readLocked() }
    }

    private fun readLocked(): StoredDatabaseKey {
        return try {
            withQuery { query ->
                CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
                CFDictionarySetValue(query, kSecReturnAttributes, kCFBooleanTrue)
                // Include unexpected syncing variants so they cannot masquerade as absence.
                CFDictionarySetValue(query, kSecAttrSynchronizable, kSecAttrSynchronizableAny)
                CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitAll)
                CFDictionarySetValue(query, kSecUseAuthenticationUI, kSecUseAuthenticationUIFail)
                memScoped {
                    val output = alloc<CFTypeRefVar>(); output.value = null
                    val status = SecItemCopyMatching(query, output.ptr)
                    try {
                        when (status) {
                            errSecItemNotFound -> StoredDatabaseKey.Missing
                            errSecSuccess -> {
                                val raw = output.value ?: return@memScoped StoredDatabaseKey.Unavailable
                                if (CFGetTypeID(raw) != CFArrayGetTypeID()) return@memScoped StoredDatabaseKey.Unavailable
                                val matches: CFArrayRef = raw.reinterpret()
                                if (CFArrayGetCount(matches) != 1L) return@memScoped StoredDatabaseKey.Unavailable
                                val entry = CFArrayGetValueAtIndex(matches, 0) ?: return@memScoped StoredDatabaseKey.Unavailable
                                if (CFGetTypeID(entry) != CFDictionaryGetTypeID()) return@memScoped StoredDatabaseKey.Unavailable
                                val attributes: CFDictionaryRef = entry.reinterpret()
                                val accessibility = CFDictionaryGetValue(attributes, kSecAttrAccessible)
                                val syncing = CFDictionaryGetValue(attributes, kSecAttrSynchronizable)
                                if (accessibility == null || !CFEqual(accessibility, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly) ||
                                    (syncing != null && CFEqual(syncing, kCFBooleanTrue))) return@memScoped StoredDatabaseKey.Unavailable
                                val value = CFDictionaryGetValue(attributes, kSecValueData)
                                    ?: return@memScoped StoredDatabaseKey.Unavailable
                                if (CFGetTypeID(value) != CFDataGetTypeID()) return@memScoped StoredDatabaseKey.Unavailable
                                val data: CFDataRef = value.reinterpret()
                                if (CFDataGetLength(data) != 32L) return@memScoped StoredDatabaseKey.Unavailable
                                val pointer = CFDataGetBytePtr(data) ?: return@memScoped StoredDatabaseKey.Unavailable
                                val bytes = ByteArray(32) { pointer[it].toByte() }
                                if (bytes.all { it == 0.toByte() }) { bytes.fill(0); StoredDatabaseKey.Unavailable }
                                else StoredDatabaseKey.Present(bytes)
                            }
                            else -> StoredDatabaseKey.Unavailable // Locked/denied/invalidated is never Missing.
                        }
                    } finally { output.value?.let { CFRelease(it) } }
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { StoredDatabaseKey.Unavailable }
    }

    override suspend fun createOnly(bytes: ByteArray): DatabaseKeyWrite = withContext(Dispatchers.Default) {
        require(bytes.size == 32 && bytes.any { it != 0.toByte() })
        processLock.withLock {
            when (val existing = readLocked()) {
                is StoredDatabaseKey.Present -> { existing.bytes.fill(0); return@withLock DatabaseKeyWrite.AlreadyExists }
                StoredDatabaseKey.Unavailable -> return@withLock DatabaseKeyWrite.Unavailable
                StoredDatabaseKey.Missing -> Unit
            }
            var submitted = false
            try {
                val data = bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), bytes.size.convert()) }
                    ?: return@withLock DatabaseKeyWrite.Unavailable
                try {
                    withQuery { query ->
                        CFDictionarySetValue(query, kSecValueData, data)
                        CFDictionarySetValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                        submitted = true
                        when (SecItemAdd(query, null)) {
                            errSecSuccess -> DatabaseKeyWrite.Stored
                            errSecDuplicateItem -> DatabaseKeyWrite.AlreadyExists
                            else -> DatabaseKeyWrite.Uncertain
                        }
                    }
                } finally { CFRelease(data) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (submitted) DatabaseKeyWrite.Uncertain else DatabaseKeyWrite.Unavailable }
        }
    }

    private inline fun <T> withQuery(block: (CFMutableDictionaryRef) -> T): T {
        val query = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
            ?: error("Unable to allocate database-key query.")
        try {
            CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(query, kSecAttrSynchronizable, kCFBooleanFalse)
            withString(service) { CFDictionarySetValue(query, kSecAttrService, it) }
            withString("installation-key") { CFDictionarySetValue(query, kSecAttrAccount, it) }
            return block(query)
        } finally { CFRelease(query) }
    }

    private inline fun <T> withString(value: String, block: (CFStringRef) -> T): T {
        require('\u0000' !in value)
        val text = CFStringCreateWithCString(null, value, kCFStringEncodingUTF8) ?: error("Unable to allocate database-key identifier.")
        try { return block(text) } finally { CFRelease(text) }
    }

    private companion object { val processLock = Mutex() }
}

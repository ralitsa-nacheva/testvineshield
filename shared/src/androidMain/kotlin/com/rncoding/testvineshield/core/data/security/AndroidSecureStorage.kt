package com.rncoding.testvineshield.core.data.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.rncoding.testvineshield.core.domain.security.SecureStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

/**
 * Preserves the deployed preference name, key alias and base64(IV):base64(ciphertext+tag)
 * encoding. A failed read never replaces keys or deletes the unreadable entry.
 * Single-process: all instances serialize key lookup/create and preference commits.
 */
class AndroidSecureStorage internal constructor(
    private val preferences: SharedPreferences,
    private val keys: AndroidStorageKeyProvider
) : SecureStorage {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences("vineyard_secure_storage", Context.MODE_PRIVATE),
        AndroidKeystoreKeyProvider()
    )

    override suspend fun get(key: String): String? = withContext(Dispatchers.IO) {
        storageLock.withLock {
            val stored = preferences.getString(key, null) ?: return@withLock null
            val parts = stored.split(':')
            require(parts.size == 2) { "Invalid secure storage entry." }
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
            require(iv.size == IV_BYTES && ciphertext.size >= TAG_BYTES) { "Invalid secure storage envelope." }
            val secret = checkNotNull(keys.find()) { "Secure storage key is unavailable." }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(TAG_BYTES * 8, iv))
            cipher.doFinal(ciphertext).decodeToString(throwOnInvalidSequence = true)
        }
    }

    override suspend fun save(key: String, value: String): Unit = withContext(Dispatchers.IO) {
        storageLock.withLock {
            val secret = keys.find() ?: run {
                // Creating a new key cannot recover ciphertext encrypted with the missing key.
                // Only explicit deletion/clear may remove old entries; no automatic reset here.
                check(preferences.all.isEmpty()) { "Secure storage key is unavailable for existing entries." }
                keys.create()
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            // Provider supplies a fresh random IV for every encryption.
            cipher.init(Cipher.ENCRYPT_MODE, secret)
            check(cipher.iv.size == IV_BYTES) { "Unexpected secure storage IV size." }
            val ciphertext = cipher.doFinal(value.encodeToByteArray())
            val envelope = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(ciphertext, Base64.NO_WRAP)
            check(preferences.edit().putString(key, envelope).commit()) { "Secure storage write was not confirmed." }
        }
    }

    override suspend fun delete(key: String): Unit = withContext(Dispatchers.IO) {
        storageLock.withLock {
            check(preferences.edit().remove(key).commit()) { "Secure storage deletion was not confirmed." }
        }
    }

    override suspend fun clear(): Unit = withContext(Dispatchers.IO) {
        storageLock.withLock {
            check(preferences.edit().clear().commit()) { "Secure storage clear was not confirmed." }
        }
    }

    private companion object {
        val storageLock = Mutex()
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
    }
}

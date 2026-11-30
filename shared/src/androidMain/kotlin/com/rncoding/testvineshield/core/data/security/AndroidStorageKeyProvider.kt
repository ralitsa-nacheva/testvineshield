package com.rncoding.testvineshield.core.data.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Keystore access is separate so tests can simulate loss without touching the app alias. */
internal interface AndroidStorageKeyProvider {
    fun find(): SecretKey?
    fun create(): SecretKey
}

internal class AndroidKeystoreKeyProvider(
    private val alias: String = "vineyard_secure_storage_key"
) : AndroidStorageKeyProvider {
    private val store by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    override fun find(): SecretKey? {
        val key = store.getKey(alias, null) ?: return null
        return key as? SecretKey ?: error("Unexpected secure storage key type.")
    }

    override fun create(): SecretKey {
        // Never replace an existing alias, including one with an unexpected entry type.
        check(!store.containsAlias(alias)) { "Secure storage key already exists." }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}

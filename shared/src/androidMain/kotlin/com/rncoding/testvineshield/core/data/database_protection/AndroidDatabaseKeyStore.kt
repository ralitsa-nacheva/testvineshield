package com.rncoding.testvineshield.core.data.database_protection

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import com.rncoding.testvineshield.core.domain.database_protection.DatabaseKeyRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Not bound in app DI yet: bootstrap/conversion must be implemented before activation. */
fun createAndroidDatabaseKeyRepository(context: Context): DatabaseKeyRepository = DatabaseKeyRepositoryImpl(
    AndroidDatabaseKeyStore(File(context.applicationContext.noBackupFilesDir, "database-protection-v1"),
        "com.rncoding.testvineshield.database-protection.wrap.v1"),
    DatabaseKeyRandom { ByteArray(32).also { SecureRandom().nextBytes(it) } }
)

/**
 * Dedicated Keystore alias + encrypted, create-only no-backup file. Reads never create anything.
 * Process mutex and OS file lock serialize creators. A partial write/orphan alias fails closed.
 * No delete/reset/overwrite API. Session storage and account lifecycle do not own these records.
 */
internal class AndroidDatabaseKeyStore(
    private val directory: File,
    private val alias: String
) : DatabaseKeyStore {
    private val keyFile get() = File(directory, KEY_FILE)
    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    override suspend fun read(): StoredDatabaseKey = withContext(Dispatchers.IO) {
        processLock.withLock { try { readLocked() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { StoredDatabaseKey.Unavailable }
        }
    }

    private fun readLocked(): StoredDatabaseKey {
        val keystore = keys()
        if (!directory.exists()) return if (keystore.containsAlias(alias)) StoredDatabaseKey.Unavailable else StoredDatabaseKey.Missing
        if (!directory.isDirectory || !directory.canRead()) return StoredDatabaseKey.Unavailable
        val children = directory.listFiles() ?: return StoredDatabaseKey.Unavailable
        if (children.any { it.name !in setOf(KEY_FILE, LOCK_FILE) || !it.isFile }) return StoredDatabaseKey.Unavailable
        if (!keyFile.exists()) return if (keystore.containsAlias(alias)) StoredDatabaseKey.Unavailable else StoredDatabaseKey.Missing
        if (!keyFile.isFile || keyFile.length() != ENVELOPE_BYTES.toLong()) return StoredDatabaseKey.Unavailable
        val envelope = DataInputStream(keyFile.inputStream()).use { input ->
            ByteArray(ENVELOPE_BYTES).also { input.readFully(it); check(input.read() == -1) }
        }
        if (!envelope.copyOfRange(0, 4).contentEquals(MAGIC)) return StoredDatabaseKey.Unavailable
        val secret = keystore.getKey(alias, null) as? SecretKey ?: return StoredDatabaseKey.Unavailable
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, envelope.copyOfRange(4, 16)))
        cipher.updateAAD(MAGIC + alias.encodeToByteArray())
        val decoded = cipher.doFinal(envelope.copyOfRange(16, ENVELOPE_BYTES))
        if (decoded.size != 32 || decoded.all { it == 0.toByte() }) {
            decoded.fill(0); return StoredDatabaseKey.Unavailable
        }
        return StoredDatabaseKey.Present(decoded)
    }

    override suspend fun createOnly(bytes: ByteArray): DatabaseKeyWrite = withContext(Dispatchers.IO) {
        require(bytes.size == 32 && bytes.any { it != 0.toByte() })
        processLock.withLock {
            var started = false
            try {
                check(directory.isDirectory || directory.mkdirs())
                RandomAccessFile(File(directory, LOCK_FILE), "rw").use { lockFile ->
                    lockFile.channel.use { channel -> channel.lock().use {
                        when (val existing = readLocked()) {
                            is StoredDatabaseKey.Present -> { existing.bytes.fill(0); return@withLock DatabaseKeyWrite.AlreadyExists }
                            StoredDatabaseKey.Unavailable -> return@withLock DatabaseKeyWrite.Unavailable
                            StoredDatabaseKey.Missing -> Unit
                        }
                        started = true
                        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .setRandomizedEncryptionRequired(true).setUserAuthenticationRequired(false).build())
                        val secret = generator.generateKey()
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.ENCRYPT_MODE, secret)
                        check(cipher.iv.size == 12)
                        cipher.updateAAD(MAGIC + alias.encodeToByteArray())
                        val envelope = MAGIC + cipher.iv + cipher.doFinal(bytes)
                        check(envelope.size == ENVELOPE_BYTES)
                        check(keyFile.createNewFile())
                        // Any incomplete file remains visible and blocks automatic key replacement.
                        FileOutputStream(keyFile).use { output -> output.write(envelope); output.flush(); output.fd.sync() }
                        syncDirectory(directory)
                        syncDirectory(checkNotNull(directory.parentFile))
                        DatabaseKeyWrite.Stored
                    } }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (started) DatabaseKeyWrite.Uncertain else DatabaseKeyWrite.Unavailable }
        }
    }

    private fun syncDirectory(path: File) {
        check(path.isDirectory)
        val descriptor = Os.open(path.absolutePath, OsConstants.O_RDONLY, 0)
        try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
    }

    private companion object {
        val processLock = Mutex()
        val MAGIC = byteArrayOf(0x56, 0x53, 0x4b, 1)
        const val ENVELOPE_BYTES = 64
        const val KEY_FILE = "installation-key.bin"
        const val LOCK_FILE = "creation.lock"
    }
}

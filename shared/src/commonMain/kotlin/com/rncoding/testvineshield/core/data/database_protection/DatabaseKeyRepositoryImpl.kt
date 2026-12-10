package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DatabaseKeyRepositoryImpl internal constructor(
    private val store: DatabaseKeyStore,
    private val random: DatabaseKeyRandom
) : DatabaseKeyRepository {
    private val lock = Mutex()

    override suspend fun load(): DatabaseKeyLoadResult = lock.withLock {
        try {
            when (val value = store.read()) {
                StoredDatabaseKey.Missing -> DatabaseKeyLoadResult.Missing
                StoredDatabaseKey.Unavailable -> DatabaseKeyLoadResult.Unavailable
                is StoredDatabaseKey.Present -> try {
                    if (!valid(value.bytes)) DatabaseKeyLoadResult.Unavailable
                    else DatabaseKeyLoadResult.Available(OwnedDatabaseKey(value.bytes.copyOf()))
                } finally { value.bytes.fill(0) }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { DatabaseKeyLoadResult.Unavailable }
    }

    override suspend fun createCandidate(): DatabaseKeyCreationResult = lock.withLock {
        var candidate: ByteArray? = null
        var writeStarted = false
        try {
            when (val existing = store.read()) {
                is StoredDatabaseKey.Present -> {
                    val isValid = valid(existing.bytes)
                    existing.bytes.fill(0)
                    return@withLock if (isValid) DatabaseKeyCreationResult.AlreadyExists else DatabaseKeyCreationResult.Unavailable
                }
                StoredDatabaseKey.Unavailable -> return@withLock DatabaseKeyCreationResult.Unavailable
                StoredDatabaseKey.Missing -> Unit
            }
            val bytes = random.bytes()
            candidate = bytes
            if (!valid(bytes)) return@withLock DatabaseKeyCreationResult.Unavailable
            writeStarted = true
            when (store.createOnly(bytes)) {
                DatabaseKeyWrite.AlreadyExists -> DatabaseKeyCreationResult.AlreadyExists
                DatabaseKeyWrite.Unavailable -> DatabaseKeyCreationResult.Unavailable
                DatabaseKeyWrite.Uncertain -> DatabaseKeyCreationResult.Uncertain
                DatabaseKeyWrite.Stored -> when (val verified = store.read()) {
                    is StoredDatabaseKey.Present -> try {
                        if (verified.bytes.contentEquals(bytes)) DatabaseKeyCreationResult.Created(OwnedDatabaseKey(bytes.copyOf()))
                        else DatabaseKeyCreationResult.Uncertain
                    } finally { verified.bytes.fill(0) }
                    else -> DatabaseKeyCreationResult.Uncertain
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (writeStarted) DatabaseKeyCreationResult.Uncertain else DatabaseKeyCreationResult.Unavailable
        } finally { candidate?.fill(0) }
    }

    private fun valid(bytes: ByteArray) = bytes.size == 32 && bytes.any { it != 0.toByte() }
}

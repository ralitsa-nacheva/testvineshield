package com.rncoding.testvineshield.core.data.database_protection

internal sealed interface StoredDatabaseKey {
    data object Missing : StoredDatabaseKey
    class Present(val bytes: ByteArray) : StoredDatabaseKey
    data object Unavailable : StoredDatabaseKey
}
internal enum class DatabaseKeyWrite { Stored, AlreadyExists, Uncertain, Unavailable }

/** Platform read returns a newly owned buffer. A store never retains the caller's write buffer. */
internal interface DatabaseKeyStore {
    suspend fun read(): StoredDatabaseKey
    /** Atomic create-only within the platform's stated process/OS contract. Never update/delete. */
    suspend fun createOnly(bytes: ByteArray): DatabaseKeyWrite
}
internal fun interface DatabaseKeyRandom { fun bytes(): ByteArray }

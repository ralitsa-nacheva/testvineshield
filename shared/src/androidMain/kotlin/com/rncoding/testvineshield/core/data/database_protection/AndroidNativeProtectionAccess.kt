package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.DatabaseKeyRepository
import java.io.File
import kotlinx.coroutines.coroutineScope

/** Caller must prevent all ordinary app/worker Room opens for this root until the scope ends. */
internal class AndroidNativeProtectionAccess(
    private val root: File,
    private val keys: DatabaseKeyRepository,
    private val room: ProtectedRoomAccess,
    private val schema: SQLiteSourceSchemaProof
) : DatabaseProtectionExclusiveAccess {
    override suspend fun <T> withSession(block:suspend (DatabaseProtectionSession)->T): T =
        AndroidProtectionJournal.withSession(root) { journal ->
            val storage=AndroidProtectionBackendStorage(root)
            val session=NativeDatabaseProtectionSession(keys,DatabaseBootstrapInventoryRepositoryImpl(storage.probe,keys),
                journal,SealiteProtectionBackend(storage,room),storage,schema)
            try { coroutineScope { block(session) } } finally { session.expire() }
        }
}

package com.rncoding.testvineshield.core.data.local.database

import androidx.room.useReaderConnection
import com.rncoding.testvineshield.core.data.database_protection.StartupDatabaseProvider
import com.rncoding.testvineshield.core.data.database_protection.RetainedDatabaseProvider
import com.rncoding.testvineshield.core.data.database_protection.ScopedProtectedDatabase
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal typealias VineshieldDatabaseProvider = RetainedDatabaseProvider<VineshieldDatabase>

internal fun createProtectedVineshieldDatabaseProvider(lifecycle:ScopedProtectedDatabase<ProtectedRoomResource>):VineshieldDatabaseProvider =
    RetainedDatabaseProvider { publish ->
        lifecycle.withDatabase { handle ->
            publish(handle.requireOpen().database)
            awaitCancellation()
        }
    }

/**
 * Legacy isolated startup-test helper only; platform DI uses the protected provider above.
 * Kept for historical isolated opening tests. No platform DI binding uses this plaintext helper.
 */
internal fun createVineshieldDatabaseProvider(factory: DatabaseFactory): StartupDatabaseProvider<VineshieldDatabase> =
    StartupDatabaseProvider(
        openAndValidate = {
            val database = buildVineshieldDatabase(factory.create())
            try {
                // Room builds lazily: acquire a connection to force migrations/generated schema
                // validation/callbacks before making the instance available to repositories.
                database.useReaderConnection { connection ->
                    connection.usePrepared("SELECT count(*) FROM sqlite_schema") { statement ->
                        check(statement.step()) { "Database startup validation did not complete." }
                    }
                }
                currentCoroutineContext().ensureActive()
                database
            } catch (error: Throwable) {
                try { database.close() } catch (_: Exception) { /* Preserve original cancellation/failure. */ }
                throw error
            }
        },
        closeUnpublished = { it.close() }
    )

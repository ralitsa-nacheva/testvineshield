package com.rncoding.testvineshield.core.data.local.database

import androidx.room.useReaderConnection
import com.rncoding.testvineshield.core.data.database_protection.StartupDatabaseProvider
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal typealias VineshieldDatabaseProvider = StartupDatabaseProvider<VineshieldDatabase>

/**
 * The single live opening boundary for platform DI. Retains the existing bundled driver/path.
 * Future protection bootstrap must choose/verify the generation BEFORE this Room open; it cannot
 * run conversion after initialize has published a pool. No plaintext fallback is added here.
 */
internal fun createVineshieldDatabaseProvider(factory: DatabaseFactory): VineshieldDatabaseProvider =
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

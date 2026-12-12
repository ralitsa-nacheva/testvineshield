package com.rncoding.testvineshield.core.data.local.database

import androidx.room.RoomDatabase
import androidx.room.useReaderConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.rncoding.testvineshield.core.data.database_protection.*
import kotlinx.coroutines.flow.MutableStateFlow

/** Private generated Room schema in RAM: no source DDL execution, source rows or disk reference. */
internal fun roomSourceSchemaProof(memoryBuilder: ()->RoomDatabase.Builder<VineshieldDatabase>): SQLiteSourceSchemaProof =
    SQLiteSourceSchemaProof {
        val driver=CanonicalMemoryDriver()
        val database=buildVineshieldDatabase(memoryBuilder(),driver)
        var failure: Throwable?=null
        try {
            database.useReaderConnection { connection ->
                // Force Room's generated schema creation before capturing metadata on its sole
                // in-memory connection, while this private reader lease is held. No pool escapes.
                connection.usePrepared("SELECT count(*) FROM user") { check(it.step()) }
                sourceSchemaSnapshot(driver.connection())
            }
        } catch(error: Throwable) { failure=error;throw error }
        finally { try { database.close() } catch(error: Exception) { if(failure==null) throw error } }
    }

private class CanonicalMemoryDriver : SQLiteDriver {
    private val captured=MutableStateFlow<SQLiteConnection?>(null)
    override fun open(fileName: String): SQLiteConnection {
        check(fileName==":memory:") { "Canonical schema must be in memory." }
        val connection=BundledSQLiteDriver().open(":memory:")
        if(!captured.compareAndSet(null,connection)) {
            connection.close()
            error("Canonical schema requires a single private connection.")
        }
        return connection
    }
    fun connection(): SQLiteConnection=checkNotNull(captured.value)
}

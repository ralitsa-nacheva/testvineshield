package com.rncoding.testvineshield.core.data.local.database

import androidx.room.RoomDatabase
import androidx.room.useReaderConnection
import com.rncoding.testvineshield.core.data.database_protection.*
import io.github.pasichdev.sealite.SealiteKey

internal class ProtectedRoomResource(val database:VineshieldDatabase,private val driver:ExistingProtectedSQLiteDriver) {
    fun close() {
        var failure:Throwable?=null
        try { database.close() } catch(error:Throwable) { failure=error;throw error }
        finally { try { driver.close() } catch(error:Throwable) {
            if(failure==null) throw error else failure.addSuppressed(error)
        } }
    }
}

/** Caller provides the fixed candidate path, never a document/archive/user-supplied filename. */
internal fun scopedProtectedRoom(
    exclusive:DatabaseProtectionExclusiveAccess,
    candidatePath:String,
    builder:(String)->RoomDatabase.Builder<VineshieldDatabase>
):ScopedProtectedDatabase<ProtectedRoomResource> = ScopedProtectedDatabase(exclusive,open={ key ->
    val driver=key.withBytes { SealiteKey.raw(it) }.use { ExistingProtectedSQLiteDriver(candidatePath,it) }
    var database:VineshieldDatabase?=null
    try {
        database=buildVineshieldDatabase(builder(candidatePath),driver)
        database.useReaderConnection { c ->
            c.usePrepared("SELECT count(*) FROM user") { check(it.step()) }
        }
        ProtectedRoomResource(database,driver)
    } catch(error:Throwable) {
        try { database?.close() } catch(cleanup:Throwable) { error.addSuppressed(cleanup) }
        try { driver.close() } catch(cleanup:Throwable) { error.addSuppressed(cleanup) }
        throw error
    }
},close={ it.close() })

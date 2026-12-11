package com.rncoding.testvineshield.core.data.local.database

import androidx.room.RoomDatabase
import androidx.room.useReaderConnection
import com.rncoding.testvineshield.core.data.database_protection.ProtectedRoomAccess

/** Same migrations/callbacks/generated schema validation as the app; never binds this pool into DI. */
internal fun roomProtectionAccess(builder: (String)->RoomDatabase.Builder<VineshieldDatabase>): ProtectedRoomAccess =
    ProtectedRoomAccess { path, driver ->
        val database=buildVineshieldDatabase(builder(path),driver)
        var failure: Throwable? = null
        try {
            database.useReaderConnection { connection ->
                connection.usePrepared("SELECT count(*) FROM user") { check(it.step()) }
            }
        } catch (error: Throwable) {
            failure=error
            throw error
        } finally {
            try { database.close() } catch (error: Exception) { if(failure==null) throw error }
        }
    }

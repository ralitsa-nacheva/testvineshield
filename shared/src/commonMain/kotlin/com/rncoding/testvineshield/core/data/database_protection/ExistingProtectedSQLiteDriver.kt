package com.rncoding.testvineshield.core.data.database_protection

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import io.github.pasichdev.sealite.SealiteDriver
import io.github.pasichdev.sealite.SealiteKey

/** No-create driver used for every lazy Room pool connection, restricted to the verified path. */
internal class ExistingProtectedSQLiteDriver(private val path:String,key:SealiteKey) : SQLiteDriver, AutoCloseable {
    private val driver=SealiteDriver(key)
    override fun open(fileName:String):SQLiteConnection {
        check(fileName==path) { "Unexpected protected database path." }
        return driver.open(path,2) // SQLITE_OPEN_READWRITE, deliberately without SQLITE_OPEN_CREATE.
    }
    override fun close() { driver.close() }
}


package com.rncoding.testvineshield.core.data.local.database

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.local.database.entities.UserEntity
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class DatabaseStartupIntegrationTest {
    private fun fixture(block: suspend (File, DatabaseFactory) -> Unit): Unit = runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(context.cacheDir,"startup-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val file=File(root,"fixture.db")
        val factory=object : DatabaseFactory {
            override fun create()=Room.databaseBuilder<VineshieldDatabase>(context,file.absolutePath)
        }
        try { block(file,factory) } finally { root.deleteRecursively() }
    }
    @Test fun noOpenBeforeStartupAndValidatedInstanceIsReused() = fixture { file,factory ->
        val provider=createVineshieldDatabaseProvider(factory)
        assertFailsWith<IllegalStateException> { provider.requireReady() }
        assertFalse(file.exists())
        provider.initialize()
        val database=provider.requireReady()
        try {
            assertTrue(file.exists())
            provider.initialize();assertSame(database,provider.requireReady())
            val id=database.userDao().insertUser(UserEntity(email="startup@example.invalid",passwordHash="SYNTHETIC_HASH",passwordSalt="SYNTHETIC_SALT"))
            assertEquals("SYNTHETIC_HASH",database.userDao().getUserById(id)?.passwordHash)
        } finally { database.close() }
    }
    @Test fun existingAccountSurvivesControlledOpening() = fixture { _,factory ->
        val original=buildVineshieldDatabase(factory.create())
        val id=try { original.userDao().insertUser(UserEntity(email="existing@example.invalid",passwordHash="EXISTING_HASH",passwordSalt="EXISTING_SALT")) }
            finally { original.close() }
        val provider=createVineshieldDatabaseProvider(factory)
        provider.initialize()
        val database=provider.requireReady()
        try { assertEquals("EXISTING_HASH",database.userDao().getUserById(id)?.passwordHash) }
        finally { database.close() }
    }
    @Test fun unsupportedSchemaIsNotPublishedOrDestructivelyReset() = fixture { file,factory ->
        BundledSQLiteDriver().open(file.absolutePath).use { connection ->
            connection.execSQL("CREATE TABLE sentinel(value TEXT NOT NULL)")
            connection.execSQL("INSERT INTO sentinel VALUES('preserved')")
            // A future version has no supported migration path;15 is a supported historical schema.
            connection.execSQL("PRAGMA user_version=18")
        }
        val provider=createVineshieldDatabaseProvider(factory)
        assertFailsWith<IllegalStateException> { provider.initialize() }
        assertFailsWith<IllegalStateException> { provider.requireReady() }
        BundledSQLiteDriver().open(file.absolutePath,1).use { connection ->
            connection.prepare("PRAGMA user_version").use { statement ->
                assertTrue(statement.step());assertEquals(18L,statement.getLong(0))
            }
            connection.prepare("SELECT name FROM sqlite_master WHERE type='table' AND name NOT GLOB 'sqlite_*' AND name<>'android_metadata'").use { statement ->
                val tables=buildSet { while(statement.step()) add(statement.getText(0)) }
                assertEquals(setOf("sentinel"),tables)
            }
            connection.prepare("SELECT value FROM sentinel").use { statement ->
                assertTrue(statement.step());assertEquals("preserved",statement.getText(0));assertFalse(statement.step())
            }
        }
    }
}

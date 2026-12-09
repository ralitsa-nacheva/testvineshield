package com.rncoding.testvineshield.core.data.backup

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SealiteAndroidQualificationTest {
    private lateinit var root: File
    private lateinit var checks: SealiteQualificationChecks
    @Before fun setup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        root = File(context.cacheDir, "sealite-qualification-${UUID.randomUUID()}")
        check(root.mkdir())
        val files = object : QualificationFiles {
            private fun file(name: String): File { require('/' !in name && '\\' !in name && ".." !in name); return File(root, name) }
            override fun path(name: String) = file(name).absolutePath
            override fun read(name: String) = file(name).readBytes()
            override fun exists(name: String) = file(name).exists()
        }
        checks = SealiteQualificationChecks(files) { path -> Room.databaseBuilder<VineshieldDatabase>(context, path) }
    }
    @After fun cleanup() { if (::root.isInitialized) check(root.deleteRecursively()) }
    @Test fun statementsAndKeyedIntegrity(): Unit = runBlocking { checks.statementsAndKeyedIntegrity() }
    @Test fun wrongKeyAndPlainReaderPreserveCiphertext(): Unit = runBlocking { checks.wrongKeyAndPlainReaderPreserveCiphertext() }
    @Test fun walAndTwoConnections(): Unit = runBlocking { checks.walAndTwoConnections() }
    @Test fun rekeySuccessPath(): Unit = runBlocking { checks.rekeySuccessPath() }
    @Test fun fullRoomSchemaConversionAndArchiveCapture(): Unit = runBlocking { checks.fullRoomSchemaConversionAndArchiveCapture() }
}

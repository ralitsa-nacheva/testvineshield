@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.backup

import androidx.room.Room
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

class SealiteIosQualificationTest {
    private var root: String? = null
    private lateinit var checks: SealiteQualificationChecks
    @BeforeTest fun setup() {
        val directory = NSTemporaryDirectory() + "sealite-qualification-" + NSUUID().UUIDString
        check(NSFileManager.defaultManager.createDirectoryAtPath(directory, true, null, null))
        root = directory
        val files = object : QualificationFiles {
            override fun path(name: String): String { require('/' !in name && '\\' !in name && ".." !in name); return "$directory/$name" }
            override fun read(name: String): ByteArray {
                val data = checkNotNull(NSData.dataWithContentsOfFile(path(name)))
                check(data.length <= Int.MAX_VALUE.toULong())
                if (data.length == 0uL) return byteArrayOf()
                return checkNotNull(data.bytes).reinterpret<ByteVar>().readBytes(data.length.toInt())
            }
            override fun exists(name: String) = NSFileManager.defaultManager.fileExistsAtPath(path(name))
        }
        checks = SealiteQualificationChecks(files) { path -> Room.databaseBuilder<VineshieldDatabase>(name = path) }
    }
    @AfterTest fun cleanup() { root?.let { check(NSFileManager.defaultManager.removeItemAtPath(it, null)) }; root = null }
    @Test fun statementsAndKeyedIntegrity(): Unit = runBlocking { checks.statementsAndKeyedIntegrity() }
    @Test fun wrongKeyAndPlainReaderPreserveCiphertext(): Unit = runBlocking { checks.wrongKeyAndPlainReaderPreserveCiphertext() }
    @Test fun walAndTwoConnections(): Unit = runBlocking { checks.walAndTwoConnections() }
    @Test fun rekeySuccessPath(): Unit = runBlocking { checks.rekeySuccessPath() }
    @Test fun fullRoomSchemaConversionAndArchiveCapture(): Unit = runBlocking { checks.fullRoomSchemaConversionAndArchiveCapture() }
}

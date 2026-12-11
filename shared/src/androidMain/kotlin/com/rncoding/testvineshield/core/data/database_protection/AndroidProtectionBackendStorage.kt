package com.rncoding.testvineshield.core.data.database_protection

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/** Private fixed root supplied under the exclusive protection session, not a document-provider URI. */
internal class AndroidProtectionBackendStorage(private val root: File) : ProtectionBackendStorage {
    override val probe: DatabaseProtectionFileProbe = AndroidDatabaseProtectionFileProbe(root)
    override fun path(file: ProtectionDatabaseFile): String {
        check(!probe.list().unavailable)
        return File(root,file.fileName).absolutePath
    }
    override fun reserveEmpty(file: ProtectionDatabaseFile) {
        check(file != ProtectionDatabaseFile.Source)
        check(!Files.isSymbolicLink(root.toPath()))
        check(root.isDirectory || root.mkdirs())
        check(!hasFootprint(file))
        FileChannel.open(File(root,file.fileName).toPath(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE).use { it.force(true) }
        for (directory in listOf(root,checkNotNull(root.parentFile))) {
            val fd=Os.open(directory.absolutePath,OsConstants.O_RDONLY,0)
            try { Os.fsync(fd) } finally { Os.close(fd) }
        }
    }
}

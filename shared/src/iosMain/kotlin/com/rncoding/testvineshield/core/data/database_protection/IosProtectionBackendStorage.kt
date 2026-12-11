@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.database_protection

import platform.Foundation.NSFileManager
import platform.posix.*

/** Private fixed root supplied under native coordination; no arbitrary archive/document paths. */
internal class IosProtectionBackendStorage(private val root: String) : ProtectionBackendStorage {
    override val probe: DatabaseProtectionFileProbe = IosDatabaseProtectionFileProbe(root)
    override fun path(file: ProtectionDatabaseFile): String {
        check(!probe.list().unavailable)
        return "$root/${file.fileName}"
    }
    override fun reserveEmpty(file: ProtectionDatabaseFile) {
        check(file != ProtectionDatabaseFile.Source)
        check(!probe.list().unavailable)
        check(NSFileManager.defaultManager.createDirectoryAtPath(root,true,null,null))
        check(!hasFootprint(file))
        val fd=open(path(file),O_CREAT or O_EXCL or O_WRONLY,0x180)
        check(fd>=0)
        try { check(fsync(fd)==0) } finally { close(fd) }
        for (directory in listOf(root,root.trimEnd('/').substringBeforeLast('/',"/").ifEmpty { "/" })) {
            val directoryFd=open(directory,O_RDONLY)
            check(directoryFd>=0)
            try { check(fsync(directoryFd)==0) } finally { close(directoryFd) }
        }
    }
}

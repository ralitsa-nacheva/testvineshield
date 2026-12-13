@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.database_protection

import platform.Foundation.NSFileManager
import platform.posix.*

/** Private fixed root supplied under native coordination; no arbitrary archive/document paths. */
internal class IosProtectionBackendStorage(private val root: String) : ProtectionBackendStorage, ProtectionCleanupFiles {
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

    override fun confirmProtectedDurable() {
        check(!probe.list().unavailable)
        for(name in listOf(DatabaseProtectionLayout.CANDIDATE)+DatabaseProtectionLayout.suffixes.map { DatabaseProtectionLayout.CANDIDATE+it }) {
            val node=probe.read(name,0)
            check(node.kind!=ProbeKind.Unavailable)
            if(name==DatabaseProtectionLayout.CANDIDATE) check(node.kind==ProbeKind.Regular && node.length>0)
            if(node.kind==ProbeKind.Regular) {
                val fd=open("$root/$name",O_RDONLY);check(fd>=0)
                try { check(fsync(fd)==0) } finally { close(fd) }
            }
        }
        for(directory in listOf(root,root.trimEnd('/').substringBeforeLast('/',"/").ifEmpty { "/" })) {
            val fd=open(directory,O_RDONLY);check(fd>=0)
            try { check(fsync(fd)==0) } finally { close(fd) }
        }
    }
    override fun removeObsolete(name:String) {
        require(name in ProtectionCleanupLayout.names)
        check(!probe.list().unavailable)
        when(probe.read(name,0).kind) {
            ProbeKind.Unavailable -> error("Obsolete path unavailable.")
            ProbeKind.Regular -> check(unlink("$root/$name")==0)
            ProbeKind.Missing -> Unit
        }
        for(directory in listOf(root,root.trimEnd('/').substringBeforeLast('/',"/").ifEmpty { "/" })) {
            val fd=open(directory,O_RDONLY)
            check(fd>=0)
            try { check(fsync(fd)==0) } finally { close(fd) }
        }
    }
}

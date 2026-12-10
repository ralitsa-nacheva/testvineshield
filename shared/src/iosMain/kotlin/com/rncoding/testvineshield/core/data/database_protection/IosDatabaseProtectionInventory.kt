@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.DatabaseBootstrapInventoryRepository
import com.rncoding.testvineshield.core.domain.database_protection.DatabaseKeyRepository
import kotlinx.cinterop.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.Foundation.*
import platform.posix.*

/** Resolves the active Documents path with create=false. No directory or database is created. */
fun createIosDatabaseBootstrapInventory(keys: DatabaseKeyRepository): DatabaseBootstrapInventoryRepository {
    val root = NSFileManager.defaultManager.URLForDirectory(NSDocumentDirectory, NSUserDomainMask, null, false, null)?.path
    val probe = if (root == null) object : DatabaseProtectionFileProbe {
        override fun list() = DirectoryProbeResult(emptySet(), true)
        override fun read(name: String, limit: Int) = FileProbeResult(ProbeKind.Unavailable)
    } else IosDatabaseProtectionFileProbe(root)
    val repository = DatabaseBootstrapInventoryRepositoryImpl(probe, keys)
    return object : DatabaseBootstrapInventoryRepository {
        override suspend fun inspect() = withContext(Dispatchers.Default) { repository.inspect() }
    }
}

internal class IosDatabaseProtectionFileProbe(private val root: String) : DatabaseProtectionFileProbe {
    private val manager get() = NSFileManager.defaultManager
    override fun list(): DirectoryProbeResult {
        return memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            error.value = null
            val attributes = manager.attributesOfItemAtPath(root, error.ptr)
            if (attributes == null) {
                val missing = error.value?.domain == NSCocoaErrorDomain && error.value?.code in setOf(NSFileNoSuchFileError.toLong(), NSFileReadNoSuchFileError.toLong())
                return@memScoped DirectoryProbeResult(emptySet(), !missing)
            }
            if (attributes[NSFileType] != NSFileTypeDirectory) return@memScoped DirectoryProbeResult(emptySet(), true)
            val names = manager.contentsOfDirectoryAtPath(root, error.ptr)
                ?: return@memScoped DirectoryProbeResult(emptySet(), true)
            DirectoryProbeResult(names.toSet())
        }
    }
    override fun read(name: String, limit: Int): FileProbeResult {
        require(name in DatabaseProtectionLayout.names && limit in 0..97)
        return memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            error.value = null
            val path = "$root/$name"
            val rootAttributes = manager.attributesOfItemAtPath(root, null)
            if (rootAttributes != null && rootAttributes[NSFileType] != NSFileTypeDirectory) return@memScoped FileProbeResult(ProbeKind.Unavailable)
            val before = manager.attributesOfItemAtPath(path, error.ptr)
            if (before == null) {
                val missing = error.value?.domain == NSCocoaErrorDomain && error.value?.code in setOf(NSFileNoSuchFileError.toLong(), NSFileReadNoSuchFileError.toLong())
                return@memScoped FileProbeResult(if (missing) ProbeKind.Missing else ProbeKind.Unavailable)
            }
            if (before[NSFileType] != NSFileTypeRegular) return@memScoped FileProbeResult(ProbeKind.Unavailable)
            val length = when (val size = before[NSFileSize]) {
                is NSNumber -> size.longLongValue
                is Number -> size.toLong()
                else -> return@memScoped FileProbeResult(ProbeKind.Unavailable)
            }
            if (length < 0) return@memScoped FileProbeResult(ProbeKind.Unavailable)
            val prefix = ByteArray(minOf(limit.toLong(), length).toInt())
            if (prefix.isNotEmpty()) {
                val file = fopen(path, "rb") ?: return@memScoped FileProbeResult(ProbeKind.Unavailable)
                try {
                    val count = prefix.usePinned { fread(it.addressOf(0), 1.convert(), prefix.size.convert(), file) }
                    if (count.toLong() != prefix.size.toLong()) return@memScoped FileProbeResult(ProbeKind.Unavailable)
                } finally { fclose(file) }
            }
            val after = manager.attributesOfItemAtPath(path, null)
                ?: return@memScoped FileProbeResult(ProbeKind.Unavailable)
            if (listOf(NSFileType, NSFileSize, NSFileModificationDate, NSFileSystemFileNumber).any { before[it] != after[it] }) FileProbeResult(ProbeKind.Unavailable)
            else FileProbeResult(ProbeKind.Regular, length, prefix)
        }
    }
}

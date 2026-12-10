package com.rncoding.testvineshield.core.data.database_protection

import android.content.Context
import com.rncoding.testvineshield.core.domain.database_protection.DatabaseBootstrapInventoryRepository
import com.rncoding.testvineshield.core.domain.database_protection.DatabaseKeyRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

/** Matches the active factory's credential-protected databases directory, without getDatabasePath mkdirs. */
fun createAndroidDatabaseBootstrapInventory(context: Context, keys: DatabaseKeyRepository): DatabaseBootstrapInventoryRepository {
    val repository = DatabaseBootstrapInventoryRepositoryImpl(AndroidDatabaseProtectionFileProbe(File(context.applicationContext.dataDir, "databases")), keys)
    return object : DatabaseBootstrapInventoryRepository {
        override suspend fun inspect() = withContext(Dispatchers.IO) { repository.inspect() }
    }
}

internal class AndroidDatabaseProtectionFileProbe(private val root: File) : DatabaseProtectionFileProbe {
    override fun list(): DirectoryProbeResult = try {
        val path = root.toPath()
        when {
            Files.isSymbolicLink(path) -> DirectoryProbeResult(emptySet(), true)
            Files.notExists(path, LinkOption.NOFOLLOW_LINKS) -> DirectoryProbeResult(emptySet())
            !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) -> DirectoryProbeResult(emptySet(), true)
            else -> root.list()?.toSet()?.let { DirectoryProbeResult(it) } ?: DirectoryProbeResult(emptySet(), true)
        }
    } catch (_: Exception) { DirectoryProbeResult(emptySet(), true) }

    override fun read(name: String, limit: Int): FileProbeResult {
        require(name in DatabaseProtectionLayout.names && limit in 0..97)
        return try {
            if (Files.isSymbolicLink(root.toPath())) return FileProbeResult(ProbeKind.Unavailable)
            val file = File(root, name); val path = file.toPath()
            val before = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (!before.isRegularFile) return FileProbeResult(ProbeKind.Unavailable)
            val prefix = ByteArray(minOf(limit.toLong(), before.size()).toInt())
            if (prefix.isNotEmpty()) DataInputStream(file.inputStream()).use { it.readFully(prefix) }
            val after = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (!after.isRegularFile || before.size() != after.size() || before.lastModifiedTime() != after.lastModifiedTime() || before.fileKey() != after.fileKey()) FileProbeResult(ProbeKind.Unavailable)
            else FileProbeResult(ProbeKind.Regular, before.size(), prefix)
        } catch (_: NoSuchFileException) { FileProbeResult(ProbeKind.Missing) }
        catch (_: Exception) { FileProbeResult(ProbeKind.Unavailable) }
    }
}

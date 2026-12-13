@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.database_protection

import kotlinx.cinterop.*
import platform.Foundation.*
import platform.posix.*

/** Coordinates cooperating journal/session callers. Ordinary Room pools need separate exclusion. */
internal object IosProtectionJournal {
    // Legacy synchronous journal callers use the same OS protocol as suspending native sessions.
    suspend fun <T> withSession(root: String, block: (DatabaseProtectionJournalStore) -> T): T =
        IosProtectionSessionLock.withSession(root) { block(it) }
}

internal class IosProtectionJournalFiles(private val root: String) : ProtectionJournalFiles {
    private val current get() = "$root/${DatabaseProtectionLayout.JOURNAL}"
    private val staged get() = "$root/${DatabaseProtectionLayout.STAGED}"
    private val probe get() = IosDatabaseProtectionFileProbe(root)
    override fun hasStaged() = probe.read(DatabaseProtectionLayout.STAGED, 0).kind != ProbeKind.Missing
    override fun readStaged(): ByteArray? {
        val result=probe.read(DatabaseProtectionLayout.STAGED,97)
        if(result.kind==ProbeKind.Missing) return null
        check(result.kind==ProbeKind.Regular && result.length<=96 && result.prefix.size.toLong()==result.length)
        return result.prefix
    }
    override fun readCurrent(): ByteArray? {
        val result = probe.read(DatabaseProtectionLayout.JOURNAL, 97)
        if (result.kind == ProbeKind.Missing) return null
        check(result.kind == ProbeKind.Regular && result.length <= 96 && result.prefix.size.toLong() == result.length)
        return result.prefix
    }
    override fun writeStaged(bytes: ByteArray) {
        check(bytes.isNotEmpty() && bytes.size <= 96)
        val fd = open(staged, O_WRONLY or O_CREAT or O_EXCL, 0x180)
        check(fd >= 0)
        try {
            var offset = 0
            bytes.usePinned { pinned ->
                while (offset < bytes.size) {
                    val count = platform.posix.write(fd, pinned.addressOf(offset), (bytes.size - offset).convert())
                    check(count > 0); offset += count.toInt()
                }
            }
            check(fsync(fd) == 0)
        } finally { close(fd) }
    }
    override fun replaceWithStaged() { check(rename(staged, current) == 0) }
    override fun confirmDurable() {
        check(probe.read(DatabaseProtectionLayout.JOURNAL, 0).kind == ProbeKind.Regular)
        for (path in listOf(current, root, root.trimEnd('/').substringBeforeLast('/', "/").ifEmpty { "/" })) {
            val fd = open(path, O_RDONLY)
            check(fd >= 0)
            try { check(fsync(fd) == 0) } finally { close(fd) }
        }
    }
}

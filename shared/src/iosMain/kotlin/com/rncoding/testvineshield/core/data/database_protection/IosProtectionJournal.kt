@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.database_protection

import kotlinx.cinterop.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.Foundation.*
import platform.posix.*

/** Coordinates journal writers only. Room/worker exclusion must be established separately. */
internal object IosProtectionJournal {
    private val processLock = Mutex()
    suspend fun <T> withSession(root: String, block: (DatabaseProtectionJournalStore) -> T): T = withContext(Dispatchers.Default) {
        processLock.withLock {
            check(!IosDatabaseProtectionFileProbe(root).list().unavailable)
            check(NSFileManager.defaultManager.createDirectoryAtPath(root, true, null, null))
            val url = NSURL.fileURLWithPath("$root/${DatabaseProtectionLayout.LOCK}")
            var called = false; var value: Any? = null; var failure: Throwable? = null
            memScoped {
                val error = alloc<ObjCObjectVar<NSError?>>(); error.value = null
                NSFileCoordinator(filePresenter = null).coordinateWritingItemAtURL(url, options = 0uL, error = error.ptr) { coordinated ->
                    val journal = DatabaseProtectionJournalStore(IosProtectionJournalFiles(root))
                    try { check(coordinated?.path == url.path); value = block(journal); called = true } catch (problem: Throwable) { failure = problem }
                    finally { journal.closeSession() }
                }
                failure?.let { throw it }
                check(called && error.value == null) { "Protection journal coordination failed." }
            }
            @Suppress("UNCHECKED_CAST")
            value as T
        }
    }
}
internal class IosProtectionJournalFiles(private val root: String) : ProtectionJournalFiles {
    private val current get() = "$root/${DatabaseProtectionLayout.JOURNAL}"
    private val staged get() = "$root/${DatabaseProtectionLayout.STAGED}"
    private val probe get() = IosDatabaseProtectionFileProbe(root)
    override fun hasStaged() = probe.read(DatabaseProtectionLayout.STAGED, 0).kind != ProbeKind.Missing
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

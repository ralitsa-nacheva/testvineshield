package com.rncoding.testvineshield.core.data.database_protection

import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption

/** Caller must separately quiesce/close every Room/worker handle. Tests pass isolated roots only. */
internal object AndroidProtectionJournal {
    private val processLock = ProtectionRootGate()
    suspend fun <T> withSession(root: File, block: suspend (DatabaseProtectionJournalStore) -> T): T = withContext(Dispatchers.IO) {
        processLock.withRoot(root.canonicalPath) {
            check(!Files.isSymbolicLink(root.toPath()))
            check(root.isDirectory || root.mkdirs())
            val lockPath = File(root, DatabaseProtectionLayout.LOCK).toPath()
            check(!Files.isSymbolicLink(lockPath))
            RandomAccessFile(lockPath.toFile(), "rw").use { file ->
                file.channel.use { channel ->
                    var lease = channel.tryLock()
                    while (lease == null) { delay(25); lease = channel.tryLock() }
                    lease.use {
                        val journal = DatabaseProtectionJournalStore(AndroidProtectionJournalFiles(root))
                        try { block(journal) } finally { journal.closeSession() }
                    }
                }
            }
        }
    }
}

internal class AndroidProtectionJournalFiles(private val root: File) : ProtectionJournalFiles {
    private val current get() = File(root, DatabaseProtectionLayout.JOURNAL)
    private val staged get() = File(root, DatabaseProtectionLayout.STAGED)
    override fun hasStaged() = AndroidDatabaseProtectionFileProbe(root).read(DatabaseProtectionLayout.STAGED, 0).kind != ProbeKind.Missing
    override fun readStaged(): ByteArray? {
        val result=AndroidDatabaseProtectionFileProbe(root).read(DatabaseProtectionLayout.STAGED,97)
        if(result.kind==ProbeKind.Missing) return null
        check(result.kind==ProbeKind.Regular && result.length<=96 && result.prefix.size.toLong()==result.length)
        return result.prefix
    }
    override fun readCurrent(): ByteArray? {
        if (Files.notExists(current.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
        check(Files.isRegularFile(current.toPath(), LinkOption.NOFOLLOW_LINKS) && current.length() <= 96)
        return DataInputStream(current.inputStream()).use { input -> ByteArray(current.length().toInt()).also { input.readFully(it); check(input.read() == -1) } }
    }
    override fun writeStaged(bytes: ByteArray) {
        check(bytes.size <= 96 && staged.createNewFile())
        FileOutputStream(staged).use { it.write(bytes); it.flush(); it.fd.sync() }
    }
    override fun replaceWithStaged() { Os.rename(staged.absolutePath, current.absolutePath) }
    override fun confirmDurable() {
        check(Files.isRegularFile(current.toPath(), LinkOption.NOFOLLOW_LINKS))
        val file = Os.open(current.absolutePath, OsConstants.O_RDONLY, 0)
        try { Os.fsync(file) } finally { Os.close(file) }
        for (directory in listOf(root, checkNotNull(root.parentFile))) {
            val fd = Os.open(directory.absolutePath, OsConstants.O_RDONLY, 0)
            try { Os.fsync(fd) } finally { Os.close(fd) }
        }
    }
}

package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.CancellationException

/** Fixed paths: no path from a journal, user input or archive is ever used. */
internal object DatabaseProtectionLayout {
    const val SOURCE = "vineshield.db"
    const val ALTERNATE = "vine_shield.db"
    const val CANDIDATE = "vineshield.protected.v1.db"
    const val JOURNAL = "vineshield.protection.v1.state"
    const val LOCK = "vineshield.protection.v1.lock"
    const val STAGED = "vineshield.protection.v1.state.next"
    const val PROVIDER_LOCK = ".vineshield.protected.v1.db.sealite.lock"
    val REFERENCES = listOf("vineshield.verification.v1.db", "vineshield.verification.retry.v1.db")
    val REFERENCE_LOCKS = REFERENCES.map { ".$it.sealite.lock" }
    // Room 2.8 keeps an empty advisory .lck file after closing its initialization lock.
    // Exact paths only; presence is not evidence that ordinary Room writers are quiesced.
    val ROOM_LOCKS = (listOf(SOURCE, CANDIDATE) + REFERENCES).map { "$it.lck" }
    val suffixes = listOf("-wal", "-shm", "-journal")
    val names = ((listOf(SOURCE, ALTERNATE, CANDIDATE) + REFERENCES).flatMap { base -> listOf(base) + suffixes.map { base + it } } + listOf(JOURNAL, LOCK, STAGED, PROVIDER_LOCK) + REFERENCE_LOCKS + ROOM_LOCKS).toSet()
    fun relevant(name: String) = name.trimStart('.').let { it.startsWith("vineshield", ignoreCase = true) || it.startsWith("vine_shield", ignoreCase = true) }
}
internal enum class ProbeKind { Missing, Regular, Unavailable }
internal class FileProbeResult(val kind: ProbeKind, val length: Long = 0, val prefix: ByteArray = byteArrayOf())
internal data class DirectoryProbeResult(val names: Set<String>, val unavailable: Boolean = false)
internal interface DatabaseProtectionFileProbe {
    fun list(): DirectoryProbeResult
    /** Read no more than limit bytes; no file/directory creation or SQLite open. */
    fun read(name: String, limit: Int): FileProbeResult
}

/** A strict, secret-free, version1 journal codec. Persistence/publication is a later stage. */
internal object ProtectionJournalCodec {
    fun encode(record: ProtectionJournal.Record): ByteArray =
        "VSP1\nsource=${record.source.name}\nphase=${record.phase.name}\n".encodeToByteArray()
    fun decode(bytes: ByteArray): ProtectionJournal = try {
        if (bytes.size > 96) ProtectionJournal.Invalid else {
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            val lines = text.split('\n')
            if (lines.size != 4 || lines[0] != "VSP1" || lines[3] != "" || !lines[1].startsWith("source=") || !lines[2].startsWith("phase=")) ProtectionJournal.Invalid
            else ProtectionJournal.Record(ProtectionSource.valueOf(lines[1].removePrefix("source=")), ProtectionPhase.valueOf(lines[2].removePrefix("phase=")))
        }
    } catch (_: Exception) { ProtectionJournal.Invalid }
}

class DatabaseBootstrapInventoryRepositoryImpl internal constructor(
    private val files: DatabaseProtectionFileProbe,
    private val keys: DatabaseKeyRepository
) : DatabaseBootstrapInventoryRepository {
    override suspend fun inspect(): DatabaseBootstrapInventory {
        try {
            val before = files.list()
            val source = observe(DatabaseProtectionLayout.SOURCE)
            val alternate = observe(DatabaseProtectionLayout.ALTERNATE)
            val candidate = observe(DatabaseProtectionLayout.CANDIDATE)
            val rawJournal = files.read(DatabaseProtectionLayout.JOURNAL, 97)
            val staged = files.read(DatabaseProtectionLayout.STAGED, 97)
            val lockUnavailable = (listOf(DatabaseProtectionLayout.LOCK, DatabaseProtectionLayout.PROVIDER_LOCK) + DatabaseProtectionLayout.REFERENCE_LOCKS)
                .any { files.read(it, 0).kind == ProbeKind.Unavailable }
            val roomLockUnavailable = DatabaseProtectionLayout.ROOM_LOCKS.any {
                val lock = files.read(it, 0)
                lock.kind == ProbeKind.Unavailable || (lock.kind == ProbeKind.Regular && lock.length != 0L)
            }
            fun decode(result:FileProbeResult):ProtectionJournal = when(result.kind) {
                ProbeKind.Missing -> ProtectionJournal.Missing
                ProbeKind.Unavailable -> ProtectionJournal.Invalid
                ProbeKind.Regular -> if(result.length==result.prefix.size.toLong()) ProtectionJournalCodec.decode(result.prefix) else ProtectionJournal.Invalid
            }
            val current=decode(rawJournal)
            val journal=if(staged.kind==ProbeKind.Missing) current else {
                val next=decode(staged) as? ProtectionJournal.Record
                if(next!=null && (current==ProtectionJournal.Missing || current is ProtectionJournal.Record) &&
                    (recoverableStagedTransition(current as? ProtectionJournal.Record,next) ||
                        (pendingCleanedTransition(current as? ProtectionJournal.Record,next) && obsoleteFilesAbsent(files)))) current
                else ProtectionJournal.Invalid
            }
            val key = when (val loaded = keys.load()) {
                DatabaseKeyLoadResult.Missing -> DatabaseKeyPresence.Missing
                DatabaseKeyLoadResult.Unavailable -> DatabaseKeyPresence.Unavailable
                is DatabaseKeyLoadResult.Available -> { loaded.key.close(); DatabaseKeyPresence.Available }
            }
            val references = DatabaseProtectionLayout.REFERENCES.mapIndexed { index, name ->
                    val state = observe(name)
                    if (files.read(DatabaseProtectionLayout.REFERENCE_LOCKS[index], 0).kind != ProbeKind.Missing)
                        state.copy(sidecars = state.sidecars + "provider-lock") else state
                }
            val after = files.list()
            return DatabaseBootstrapInventory(source, candidate, alternate, key, journal,
                (before.names + after.names).filter { DatabaseProtectionLayout.relevant(it) && it !in DatabaseProtectionLayout.names }.toSet(),
                before.unavailable || after.unavailable || before.names != after.names || lockUnavailable || roomLockUnavailable,
                references = references)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            val bad = DatabaseFileState(DatabaseFileKind.Unavailable)
            return DatabaseBootstrapInventory(bad, bad, bad, DatabaseKeyPresence.Unavailable, ProtectionJournal.Invalid, storageUnavailable = true)
        }
    }
    private fun observe(base: String): DatabaseFileState {
        val result = files.read(base, 16)
        var unavailable = result.kind == ProbeKind.Unavailable
        val sidecars = DatabaseProtectionLayout.suffixes.filter { suffix ->
            val sidecar = files.read(base + suffix, 0)
            if (sidecar.kind == ProbeKind.Unavailable) unavailable = true
            sidecar.kind != ProbeKind.Missing
        }.toSet()
        val kind = when {
            unavailable -> DatabaseFileKind.Unavailable
            result.kind == ProbeKind.Missing -> DatabaseFileKind.Missing
            result.length == 0L -> DatabaseFileKind.Empty
            result.length < 16 || result.prefix.size != 16 -> DatabaseFileKind.Opaque
            result.prefix.contentEquals("SQLite format 3\u0000".encodeToByteArray()) -> DatabaseFileKind.PlaintextHeader
            else -> DatabaseFileKind.Opaque
        }
        return DatabaseFileState(kind, sidecars)
    }
}

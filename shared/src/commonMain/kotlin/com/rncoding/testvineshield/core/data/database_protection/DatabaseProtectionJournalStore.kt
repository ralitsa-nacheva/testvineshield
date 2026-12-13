package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.CancellationException

internal enum class JournalCommit { Confirmed, Conflict, Unavailable, Uncertain }
internal interface ProtectionJournalFiles {
    fun hasStaged(): Boolean
    /** Bounded staged bytes; null defaults to preserving an unsupported staged state. */
    fun readStaged(): ByteArray? = null
    fun readCurrent(): ByteArray?
    fun writeStaged(bytes: ByteArray)
    fun replaceWithStaged()
    /** Sync current file and parent directory before claiming confirmation. */
    fun confirmDurable()
}

/** Only valid during a native exclusive-journal session. Not a database-writer exclusion proof. */
internal class DatabaseProtectionJournalStore(private val files: ProtectionJournalFiles) {
    private var live = true
    fun closeSession() { live = false }
    fun transition(expected: ProtectionJournal.Record?, next: ProtectionJournal.Record, resumeCleanup:Boolean=false): JournalCommit {
        if (!live) return JournalCommit.Unavailable
        if (!allowed(expected, next)) return JournalCommit.Conflict
        var started = false
        return try {
            val staged=files.hasStaged()
            val raw = files.readCurrent()
            val decoded = raw?.let { ProtectionJournalCodec.decode(it) }
            if (decoded != null && decoded !is ProtectionJournal.Record) return JournalCommit.Unavailable
            if(staged) {
                // The coordinator has just repeated the current phase's proofs. Reuse only the
                // exact bytes it now intends to publish; never rewrite or silently discard them.
                if(decoded!=expected || !(recoverableStagedTransition(expected,next) || (resumeCleanup && pendingCleanedTransition(expected,next))) ||
                    files.readStaged()?.contentEquals(ProtectionJournalCodec.encode(next))!=true) return JournalCommit.Uncertain
                started=true
                files.replaceWithStaged()
                files.confirmDurable()
                return if(!files.hasStaged() && files.readCurrent()?.contentEquals(ProtectionJournalCodec.encode(next))==true)
                    JournalCommit.Confirmed else JournalCommit.Uncertain
            }
            if (decoded == next) {
                started = true; files.confirmDurable(); return JournalCommit.Confirmed
            }
            if (decoded != expected) return JournalCommit.Conflict
            started = true
            files.writeStaged(ProtectionJournalCodec.encode(next))
            files.replaceWithStaged()
            files.confirmDurable()
            if (files.hasStaged() || files.readCurrent()?.contentEquals(ProtectionJournalCodec.encode(next)) != true) JournalCommit.Uncertain
            else JournalCommit.Confirmed
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (started) JournalCommit.Uncertain else JournalCommit.Unavailable }
    }
    private fun allowed(previous: ProtectionJournal.Record?, next: ProtectionJournal.Record): Boolean =
        if (previous == null) next.phase == ProtectionPhase.Preparing
        else previous.source == next.source && next.phase.ordinal == previous.phase.ordinal + 1
}

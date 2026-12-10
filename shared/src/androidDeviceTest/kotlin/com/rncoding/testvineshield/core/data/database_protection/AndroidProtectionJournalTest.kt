package com.rncoding.testvineshield.core.data.database_protection

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class AndroidProtectionJournalTest {
    private lateinit var root: File
    private val first = ProtectionJournal.Record(ProtectionSource.Plaintext, ProtectionPhase.Preparing)
    @Before fun setup() { root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "p06d-tests-${UUID.randomUUID()}") }
    @After fun cleanup() { root.deleteRecursively() }
    @Test fun replacementReopensAndEscapedSessionCannotWrite(): Unit = runBlocking {
        lateinit var escaped: DatabaseProtectionJournalStore
        AndroidProtectionJournal.withSession(root) { journal -> escaped = journal; assertEquals(JournalCommit.Confirmed, journal.transition(null, first)) }
        val next = first.copy(phase = ProtectionPhase.Copying)
        assertEquals(JournalCommit.Unavailable, escaped.transition(first, next))
        AndroidProtectionJournal.withSession(root) { assertEquals(JournalCommit.Confirmed, it.transition(first, next)) }
        assertEquals(next, ProtectionJournalCodec.decode(File(root, DatabaseProtectionLayout.JOURNAL).readBytes()))
        assertFalse(File(root, DatabaseProtectionLayout.STAGED).exists())
    }
    @Test fun stagedCrashRemnantPreservesCurrentAndRemnant(): Unit = runBlocking {
        AndroidProtectionJournal.withSession(root) { assertEquals(JournalCommit.Confirmed, it.transition(null, first)) }
        val current = File(root, DatabaseProtectionLayout.JOURNAL).readBytes(); val partial = File(root, DatabaseProtectionLayout.STAGED); partial.writeBytes(byteArrayOf(1, 2))
        AndroidProtectionJournal.withSession(root) { assertEquals(JournalCommit.Uncertain, it.transition(first, first.copy(phase = ProtectionPhase.Copying))) }
        assertContentEquals(current, File(root, DatabaseProtectionLayout.JOURNAL).readBytes()); assertContentEquals(byteArrayOf(1, 2), partial.readBytes())
    }
    @Test fun concurrentSessionsDoNotOverwriteConflictingIntent(): Unit = runBlocking {
        val results = coroutineScope { awaitAll(
            async { AndroidProtectionJournal.withSession(root) { it.transition(null, first) } },
            async { AndroidProtectionJournal.withSession(root) { it.transition(null, first.copy(source = ProtectionSource.Fresh)) } }) }
        assertEquals(1, results.count { it == JournalCommit.Confirmed }); assertEquals(1, results.count { it == JournalCommit.Conflict })
    }
    @Test fun malformedCurrentIsPreserved(): Unit = runBlocking {
        check(root.mkdirs()); val file = File(root, DatabaseProtectionLayout.JOURNAL); file.writeBytes("bad".encodeToByteArray())
        AndroidProtectionJournal.withSession(root) { assertEquals(JournalCommit.Unavailable, it.transition(null, first)) }
        assertContentEquals("bad".encodeToByteArray(), file.readBytes())
    }
}

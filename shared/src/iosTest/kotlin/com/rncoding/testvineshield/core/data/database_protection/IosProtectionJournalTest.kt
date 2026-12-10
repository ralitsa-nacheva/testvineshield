@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.runBlocking
import platform.Foundation.*
import kotlin.test.*

class IosProtectionJournalTest {
    private var root = ""
    private val first = ProtectionJournal.Record(ProtectionSource.Plaintext, ProtectionPhase.Preparing)
    @BeforeTest fun setup() { root = NSTemporaryDirectory() + "p06d-tests-" + NSUUID().UUIDString }
    @AfterTest fun cleanup() { if (NSFileManager.defaultManager.fileExistsAtPath(root)) check(NSFileManager.defaultManager.removeItemAtPath(root, null)) }
    @Test fun coordinatedReplacementReopensAndExpires(): Unit = runBlocking {
        lateinit var escaped: DatabaseProtectionJournalStore
        IosProtectionJournal.withSession(root) { escaped = it; assertEquals(JournalCommit.Confirmed, it.transition(null, first)) }
        val next = first.copy(phase = ProtectionPhase.Copying)
        assertEquals(JournalCommit.Unavailable, escaped.transition(first, next))
        IosProtectionJournal.withSession(root) { assertEquals(JournalCommit.Confirmed, it.transition(first, next)) }
        assertEquals(next, ProtectionJournalCodec.decode(checkNotNull(IosProtectionJournalFiles(root).readCurrent())))
    }
    @Test fun staleExpectedIntentCannotReplaceCurrent(): Unit = runBlocking {
        IosProtectionJournal.withSession(root) { assertEquals(JournalCommit.Confirmed, it.transition(null, first)) }
        IosProtectionJournal.withSession(root) { assertEquals(JournalCommit.Conflict, it.transition(null, first.copy(source = ProtectionSource.Fresh))) }
        assertEquals(first, ProtectionJournalCodec.decode(checkNotNull(IosProtectionJournalFiles(root).readCurrent())))
    }
    @Test fun stagedCrashRemnantIsPreserved(): Unit = runBlocking {
        IosProtectionJournal.withSession(root) { assertEquals(JournalCommit.Confirmed, it.transition(null, first)) }
        val files = IosProtectionJournalFiles(root); files.writeStaged("partial".encodeToByteArray())
        IosProtectionJournal.withSession(root) { assertEquals(JournalCommit.Uncertain, it.transition(first, first.copy(phase = ProtectionPhase.Copying))) }
        assertTrue(files.hasStaged()); assertEquals(first, ProtectionJournalCodec.decode(checkNotNull(files.readCurrent())))
    }
}

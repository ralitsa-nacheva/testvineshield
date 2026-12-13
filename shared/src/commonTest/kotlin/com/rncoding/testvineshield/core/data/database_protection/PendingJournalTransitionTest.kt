package com.rncoding.testvineshield.core.data.database_protection
import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*
class PendingJournalTransitionTest {
    private val first=ProtectionJournal.Record(ProtectionSource.Fresh,ProtectionPhase.Preparing)
    private class Files:DatabaseProtectionFileProbe,ProtectionJournalFiles {
        val data=mutableMapOf<String,ByteArray>();var writes=0;var renames=0;var syncs=0;var failSync=false
        override fun list()=DirectoryProbeResult(data.keys.toSet())
        override fun read(name:String,limit:Int):FileProbeResult {
            val bytes=data[name] ?: return FileProbeResult(ProbeKind.Missing)
            return FileProbeResult(ProbeKind.Regular,bytes.size.toLong(),bytes.take(limit).toByteArray())
        }
        override fun hasStaged()=DatabaseProtectionLayout.STAGED in data
        override fun readStaged()=data[DatabaseProtectionLayout.STAGED]
        override fun readCurrent()=data[DatabaseProtectionLayout.JOURNAL]
        override fun writeStaged(bytes:ByteArray) { writes++;error("Existing stage must not be overwritten") }
        override fun replaceWithStaged() { renames++;data[DatabaseProtectionLayout.JOURNAL]=checkNotNull(data.remove(DatabaseProtectionLayout.STAGED)) }
        override fun confirmDurable() { syncs++;check(!failSync) }
    }
    private val keys=object:DatabaseKeyRepository {
        override suspend fun load():DatabaseKeyLoadResult=DatabaseKeyLoadResult.Missing
        override suspend fun createCandidate():DatabaseKeyCreationResult=error("Must not create")
    }
    @Test fun initialStageLeavesInventoryAtMissingUntilIntentIsConfirmed():Unit=runBlocking {
        val f=Files();f.data[DatabaseProtectionLayout.STAGED]=ProtectionJournalCodec.encode(first)
        assertEquals(ProtectionJournal.Missing,DatabaseBootstrapInventoryRepositoryImpl(f,keys).inspect().journal)
        assertEquals(JournalCommit.Confirmed,DatabaseProtectionJournalStore(f).transition(null,first))
        assertEquals(0,f.writes);assertEquals(1,f.renames);assertEquals(1,f.syncs)
    }
    @Test fun adjacentStageLeavesInventoryAtPreviousPhase():Unit=runBlocking {
        val f=Files();f.data[DatabaseProtectionLayout.JOURNAL]=ProtectionJournalCodec.encode(first)
        f.data[DatabaseProtectionLayout.STAGED]=ProtectionJournalCodec.encode(first.copy(phase=ProtectionPhase.Copying))
        assertEquals(first,DatabaseBootstrapInventoryRepositoryImpl(f,keys).inspect().journal)
        assertEquals(0,f.renames)
    }
    @Test fun nextStageCanBePublishedOnlyForExactRequestedTransition() {
        val f=Files();f.data[DatabaseProtectionLayout.JOURNAL]=ProtectionJournalCodec.encode(first)
        val next=first.copy(phase=ProtectionPhase.Copying);val bytes=ProtectionJournalCodec.encode(next);f.data[DatabaseProtectionLayout.STAGED]=bytes
        assertEquals(JournalCommit.Confirmed,DatabaseProtectionJournalStore(f).transition(first,next))
        assertContentEquals(bytes,f.readCurrent());assertFalse(f.hasStaged());assertEquals(0,f.writes)
    }
    @Test fun conflictingStagedSourceIsPreserved():Unit=runBlocking {
        val f=Files();val bytes=ProtectionJournalCodec.encode(first.copy(source=ProtectionSource.Plaintext));f.data[DatabaseProtectionLayout.STAGED]=bytes
        assertEquals(JournalCommit.Uncertain,DatabaseProtectionJournalStore(f).transition(null,first))
        assertContentEquals(bytes,f.readStaged());assertEquals(0,f.renames)
    }
    @Test fun malformedDuplicateAndSkippedStagesRemainInvalid():Unit=runBlocking {
        for(bytes in listOf(byteArrayOf(1),ProtectionJournalCodec.encode(first),ProtectionJournalCodec.encode(first.copy(phase=ProtectionPhase.Active)))) {
            val f=Files();f.data[DatabaseProtectionLayout.JOURNAL]=ProtectionJournalCodec.encode(first);f.data[DatabaseProtectionLayout.STAGED]=bytes
            assertEquals(ProtectionJournal.Invalid,DatabaseBootstrapInventoryRepositoryImpl(f,keys).inspect().journal)
            assertContentEquals(bytes,f.readStaged());assertEquals(0,f.renames)
        }
    }
    @Test fun pendingCleanupCannotBeReconciledByConversionPolicy():Unit=runBlocking {
        val active=first.copy(phase=ProtectionPhase.Active);val cleaned=first.copy(phase=ProtectionPhase.Cleaned)
        assertFalse(recoverableStagedTransition(active,cleaned))
        val f=Files();f.data[DatabaseProtectionLayout.SOURCE]="SQLite format 3\u0000".encodeToByteArray();f.data[DatabaseProtectionLayout.JOURNAL]=ProtectionJournalCodec.encode(active);f.data[DatabaseProtectionLayout.STAGED]=ProtectionJournalCodec.encode(cleaned)
        assertEquals(ProtectionJournal.Invalid,DatabaseBootstrapInventoryRepositoryImpl(f,keys).inspect().journal)
        assertEquals(JournalCommit.Uncertain,DatabaseProtectionJournalStore(f).transition(active,cleaned));assertEquals(0,f.renames)
    }
    @Test fun uncertainSyncNeverClaimsSuccessfulReconciliation() {
        val f=Files();f.data[DatabaseProtectionLayout.STAGED]=ProtectionJournalCodec.encode(first);f.failSync=true
        assertEquals(JournalCommit.Uncertain,DatabaseProtectionJournalStore(f).transition(null,first));assertEquals(0,f.writes)
    }
    @Test fun changedCurrentCannotBeOverwrittenByStagedIntent() {
        val f=Files();f.data[DatabaseProtectionLayout.JOURNAL]=ProtectionJournalCodec.encode(first.copy(source=ProtectionSource.Plaintext));f.data[DatabaseProtectionLayout.STAGED]=ProtectionJournalCodec.encode(first.copy(phase=ProtectionPhase.Copying))
        assertEquals(JournalCommit.Uncertain,DatabaseProtectionJournalStore(f).transition(first,first.copy(phase=ProtectionPhase.Copying)));assertEquals(0,f.renames)
    }
}

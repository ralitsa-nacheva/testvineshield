package com.rncoding.testvineshield.core.data.database_protection
import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*
class ProtectionCleanupPolicyTest {
    @Test fun removalAllowlistContainsOnlyFourteenObsoletePaths() {
        val names=ProtectionCleanupLayout.names
        assertEquals(14,names.size);assertEquals(14,names.toSet().size)
        assertTrue(names.all { it in DatabaseProtectionLayout.names })
        assertFalse(DatabaseProtectionLayout.CANDIDATE in names)
        assertFalse(DatabaseProtectionLayout.JOURNAL in names);assertFalse(DatabaseProtectionLayout.STAGED in names)
        assertFalse(DatabaseProtectionLayout.LOCK in names);assertFalse(DatabaseProtectionLayout.PROVIDER_LOCK in names)
        assertFalse(DatabaseProtectionLayout.ALTERNATE in names)
    }
    @Test fun everyMainFollowsItsSidecarsAndPlaintextMainIsLast() {
        val names=ProtectionCleanupLayout.names
        for(base in DatabaseProtectionLayout.REFERENCES+DatabaseProtectionLayout.SOURCE)
            for(suffix in DatabaseProtectionLayout.suffixes) assertTrue(names.indexOf(base+suffix)<names.indexOf(base))
        assertEquals(DatabaseProtectionLayout.SOURCE,names.last())
    }
    @Test fun pendingCleanedNeedsAnActiveRecordOfTheSameSource() {
        val active=ProtectionJournal.Record(ProtectionSource.Plaintext,ProtectionPhase.Active);val cleaned=active.copy(phase=ProtectionPhase.Cleaned)
        assertTrue(pendingCleanedTransition(active,cleaned))
        assertFalse(pendingCleanedTransition(null,cleaned))
        assertFalse(pendingCleanedTransition(active.copy(phase=ProtectionPhase.Verified),cleaned))
        assertFalse(pendingCleanedTransition(active,cleaned.copy(source=ProtectionSource.Fresh)))
        assertFalse(recoverableStagedTransition(active,cleaned))
    }
    @Test fun pendingCleanedExposesOnlyActiveAndOnlyAfterAllObsoletePathsAreMissing():Unit=runBlocking {
        val active=ProtectionJournal.Record(ProtectionSource.Plaintext,ProtectionPhase.Active)
        val current=ProtectionJournalCodec.encode(active);val staged=ProtectionJournalCodec.encode(active.copy(phase=ProtectionPhase.Cleaned))
        var obsolete: String?=null
        val probe=object:DatabaseProtectionFileProbe {
            override fun list()=DirectoryProbeResult(setOf(DatabaseProtectionLayout.JOURNAL,DatabaseProtectionLayout.STAGED)+listOfNotNull(obsolete))
            override fun read(name:String,limit:Int):FileProbeResult {
                val bytes=when(name) { DatabaseProtectionLayout.JOURNAL->current;DatabaseProtectionLayout.STAGED->staged;obsolete->byteArrayOf(1);else->return FileProbeResult(ProbeKind.Missing) }
                return FileProbeResult(ProbeKind.Regular,bytes.size.toLong(),bytes.take(limit).toByteArray())
            }
        }
        val keys=object:DatabaseKeyRepository {
            override suspend fun load():DatabaseKeyLoadResult=DatabaseKeyLoadResult.Missing
            override suspend fun createCandidate():DatabaseKeyCreationResult=error("Must not create")
        }
        assertEquals(active,DatabaseBootstrapInventoryRepositoryImpl(probe,keys).inspect().journal)
        for(name in ProtectionCleanupLayout.names) {
            obsolete=name;assertEquals(ProtectionJournal.Invalid,DatabaseBootstrapInventoryRepositoryImpl(probe,keys).inspect().journal)
        }
    }
}

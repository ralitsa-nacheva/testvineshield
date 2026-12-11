package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.domain.database_protection.*
import kotlin.test.*

class ProtectionReferencePolicyTest {
    private val absent=DatabaseFileState(DatabaseFileKind.Missing)
    private fun state(phase: ProtectionPhase?=null, reference: DatabaseFileState=absent) = DatabaseBootstrapInventory(
        DatabaseFileState(DatabaseFileKind.PlaintextHeader),
        if(phase==null) absent else DatabaseFileState(DatabaseFileKind.Opaque),absent,
        if(phase==null) DatabaseKeyPresence.Missing else DatabaseKeyPresence.Available,
        if(phase==null) ProtectionJournal.Missing else ProtectionJournal.Record(ProtectionSource.Plaintext,phase),
        references=listOf(reference))
    @Test fun untrackedReferenceNeverAuthorizesIntent() {
        assertEquals(DatabaseBootstrapDecision.Recover(DatabaseRecoveryReason.UntrackedReferences),DatabaseBootstrapPlanner.decide(state(reference=DatabaseFileState(DatabaseFileKind.Opaque)),true))
    }
    @Test fun plaintextReferenceAlwaysStops() {
        assertEquals(DatabaseBootstrapDecision.Recover(DatabaseRecoveryReason.PlaintextReference),DatabaseBootstrapPlanner.decide(state(ProtectionPhase.Active,DatabaseFileState(DatabaseFileKind.PlaintextHeader)),true))
    }
    @Test fun referenceStorageErrorStops() {
        assertEquals(DatabaseBootstrapDecision.Recover(DatabaseRecoveryReason.StorageUnavailable),DatabaseBootstrapPlanner.decide(state(ProtectionPhase.Verified,DatabaseFileState(DatabaseFileKind.Unavailable)),true))
    }
    @Test fun recordedReferenceStillRequiresNativeMigrationProof() {
        assertEquals(DatabaseBootstrapDecision.VerifyCandidate(ProtectionPhase.Verified),DatabaseBootstrapPlanner.decide(state(ProtectionPhase.Verified,DatabaseFileState(DatabaseFileKind.Opaque)),true))
    }
    @Test fun activeReferenceKeepsCleanupPendingWithoutPlaintextOriginal() {
        val s=state(ProtectionPhase.Active,DatabaseFileState(DatabaseFileKind.Opaque)).copy(source=absent)
        assertEquals(DatabaseBootstrapDecision.VerifyActive(true),DatabaseBootstrapPlanner.decide(s,true))
    }
    @Test fun cleanedReferenceMismatchIsPreserved() {
        val s=state(ProtectionPhase.Cleaned,DatabaseFileState(DatabaseFileKind.Empty)).copy(source=absent)
        assertEquals(DatabaseBootstrapDecision.Recover(DatabaseRecoveryReason.CleanupStateMismatch),DatabaseBootstrapPlanner.decide(s,true))
    }
    @Test fun providerOnlyReferenceIsAlsoTracked() {
        val s=state(reference=DatabaseFileState(DatabaseFileKind.Missing,setOf("provider-lock")))
        assertEquals(DatabaseBootstrapDecision.Recover(DatabaseRecoveryReason.UntrackedReferences),DatabaseBootstrapPlanner.decide(s,true))
    }
    @Test fun missingCandidateWithReferenceCannotRegenerateOrBuild() {
        val s=state(ProtectionPhase.Preparing,DatabaseFileState(DatabaseFileKind.Opaque)).copy(candidate=absent,key=DatabaseKeyPresence.Missing)
        assertEquals(DatabaseBootstrapDecision.Recover(DatabaseRecoveryReason.MissingCandidate),DatabaseBootstrapPlanner.decide(s,true))
    }
}

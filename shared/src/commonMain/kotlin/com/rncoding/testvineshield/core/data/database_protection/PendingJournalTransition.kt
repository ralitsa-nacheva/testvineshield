package com.rncoding.testvineshield.core.data.database_protection
import com.rncoding.testvineshield.core.domain.database_protection.*

/** A staged record is an intent, never proof that the next phase's work completed. */
internal fun recoverableStagedTransition(current:ProtectionJournal.Record?,next:ProtectionJournal.Record):Boolean {
    if(next.phase==ProtectionPhase.Cleaned) return false // Cleanup uses the separate absence and active-proof gate.
    return if(current==null) next.phase==ProtectionPhase.Preparing
    else current.source==next.source && next.phase.ordinal==current.phase.ordinal+1
}

/** Cleanup resumption additionally requires absence of every obsolete file and fresh active proof. */
internal fun pendingCleanedTransition(current:ProtectionJournal.Record?,next:ProtectionJournal.Record):Boolean =
    current?.phase==ProtectionPhase.Active && next.phase==ProtectionPhase.Cleaned && current.source==next.source

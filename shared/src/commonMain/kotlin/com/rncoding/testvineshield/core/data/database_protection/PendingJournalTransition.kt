package com.rncoding.testvineshield.core.data.database_protection
import com.rncoding.testvineshield.core.domain.database_protection.*

/** A staged record is an intent, never proof that the next phase's work completed. */
internal fun recoverableStagedTransition(current:ProtectionJournal.Record?,next:ProtectionJournal.Record):Boolean {
    if(next.phase==ProtectionPhase.Cleaned) return false // Cleanup has a separate future proof/ownership gate.
    return if(current==null) next.phase==ProtectionPhase.Preparing
    else current.source==next.source && next.phase.ordinal==current.phase.ordinal+1
}

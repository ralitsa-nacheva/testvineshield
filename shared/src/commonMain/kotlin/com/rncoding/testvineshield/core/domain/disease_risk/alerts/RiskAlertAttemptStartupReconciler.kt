package com.rncoding.testvineshield.core.domain.disease_risk.alerts

/** Counts from this process/database startup pass, cached after successful completion. */
data class RiskAttemptStartupOutcome(val interrupted:Long,val retainedForClock:Long)
/** A shared process/database barrier. Never authorizes resuming pending/imported work. */
interface RiskAlertAttemptStartupReconciler {
 suspend fun reconcile():RiskAttemptStartupOutcome
}

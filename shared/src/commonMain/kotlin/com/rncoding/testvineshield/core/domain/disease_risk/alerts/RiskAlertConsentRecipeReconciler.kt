package com.rncoding.testvineshield.core.domain.disease_risk.alerts

/** System startup maintenance, after protected database validation, before app initialization succeeds. */
fun interface RiskAlertConsentRecipeReconciler {
    /** Revoke obsolete grants and retain original recipe/owner with a null system actor. */
    suspend fun reconcile():Long
}

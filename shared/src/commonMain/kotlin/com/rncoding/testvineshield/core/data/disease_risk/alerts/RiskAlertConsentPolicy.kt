package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertPolicy

/** Shared by explicit decisions and recipe revocation; identity lives beside the alert rules. */
internal object RiskAlertConsentPolicy { const val VERSION=RiskAlertPolicy.CONSENT_VERSION }

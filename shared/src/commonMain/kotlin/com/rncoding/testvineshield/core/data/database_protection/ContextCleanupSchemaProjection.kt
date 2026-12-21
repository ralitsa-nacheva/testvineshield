package com.rncoding.testvineshield.core.data.database_protection

import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskContextCleanupTrigger

/** Trusted generated20 metadata only. Never executes SQL obtained from a database/archive. */
internal fun legacyContextTriggers(canonical:SourceSchemaSnapshot):List<List<String?>> {
 require(canonical.version==20L)
 val current=listOf(RiskContextCleanupTrigger.name,"vineyard",RiskContextCleanupTrigger.createStatement)
 check(canonical.triggers.count {it.firstOrNull()==RiskContextCleanupTrigger.name}==1 && current in canonical.triggers) {"Canonical context trigger is unavailable."}
 return canonical.triggers.map {if(it==current)listOf(RiskContextCleanupTrigger.name,"vineyard",RiskContextCleanupTrigger.legacyCreateStatement) else it}
}

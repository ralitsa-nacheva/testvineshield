package com.rncoding.testvineshield.core.data.database_protection

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskContextCleanupTrigger

/** Test-only structural14/15 fixture conversion, while caller owns its existing transaction.
 * Restore the historical trigger BEFORE removing runtime tables or renaming any parent table.
 * Not a production downgrade/migration or a substitute for source-schema validation.
 */
internal fun restoreLegacyContextTriggerForFixture(connection:SQLiteConnection) {
 connection.prepare("SELECT tbl_name,sql FROM sqlite_schema WHERE type='trigger' AND name='weather_source_change'").use {
  check(it.step() && it.getText(0)=="vineyard" && it.getText(1)==RiskContextCleanupTrigger.createStatement && !it.step()) {"Expected current context trigger in fixture."}
 }
 connection.execSQL("DROP TRIGGER weather_source_change")
 connection.execSQL(RiskContextCleanupTrigger.legacyCreateStatement)
}

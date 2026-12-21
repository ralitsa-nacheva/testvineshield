package com.rncoding.testvineshield.core.data.local.database.migrations

import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskContextCleanupTrigger

/** Room owns the transaction. No source SQL or application-row mutation occurs here. */
val MIGRATION_19_20=object:Migration(19,20) {
 override fun migrate(connection:SQLiteConnection) {installPreservingContextCleanup(connection)}
}
internal val CONTEXT_CLEANUP_CALLBACK=object:RoomDatabase.Callback() {
 override fun onCreate(connection:SQLiteConnection) {installPreservingContextCleanup(connection)}
}
internal fun installPreservingContextCleanup(connection:SQLiteConnection) {
 connection.prepare("SELECT tbl_name,sql FROM sqlite_schema WHERE type='trigger' AND name='weather_source_change'").use {
  check(it.step() && it.getText(0)=="vineyard" && it.getText(1)==RiskContextCleanupTrigger.legacyCreateStatement && !it.step()) {"Unexpected context cleanup source trigger."}
 }
 RiskContextCleanupTrigger.replacementStatements.forEach(connection::execSQL)
}

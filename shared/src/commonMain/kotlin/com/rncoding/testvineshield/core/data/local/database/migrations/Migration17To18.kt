package com.rncoding.testvineshield.core.data.local.database.migrations
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertAttemptSchema
val MIGRATION_17_18=object:Migration(17,18) {
 override fun migrate(connection:SQLiteConnection) {RiskAlertAttemptSchema.statements.forEach(connection::execSQL)}
}
val RISK_ATTEMPT_CALLBACK=object:RoomDatabase.Callback() {
 override fun onCreate(connection:SQLiteConnection) {
  connection.prepare("SELECT count(*) FROM risk_alert_attempt").use {check(it.step() && it.getLong(0)==0L)}
  connection.execSQL("DROP TABLE risk_alert_attempt")
  RiskAlertAttemptSchema.statements.forEach(connection::execSQL)
 }
}

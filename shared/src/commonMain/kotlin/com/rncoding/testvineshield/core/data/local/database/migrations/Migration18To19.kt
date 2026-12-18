package com.rncoding.testvineshield.core.data.local.database.migrations
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskInputFailureSchema
val MIGRATION_18_19=object:Migration(18,19) {
 override fun migrate(connection:SQLiteConnection) {RiskInputFailureSchema.statements.forEach(connection::execSQL)}
}
val RISK_FAILURE_CALLBACK=object:RoomDatabase.Callback() {
 override fun onCreate(connection:SQLiteConnection) {
  connection.prepare("SELECT count(*) FROM risk_input_failure").use {check(it.step() && it.getLong(0)==0L)}
  connection.execSQL("DROP TABLE risk_input_failure")
  RiskInputFailureSchema.statements.forEach(connection::execSQL)
 }
}

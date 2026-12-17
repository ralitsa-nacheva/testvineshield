package com.rncoding.testvineshield.core.data.local.database.migrations

import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertConsentSchema
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertConsentRevocationSchema

val MIGRATION_16_17 = object : Migration(16,17) {
    override fun migrate(connection:SQLiteConnection) { installConsentSchema(connection) }
}
private fun installConsentSchema(connection:SQLiteConnection) {
    (RiskAlertConsentSchema.statements+RiskAlertConsentRevocationSchema.statements).forEach(connection::execSQL)
}
/** Fresh Room tables are empty; replace only these two to install the same CHECK constraints as migration.
 * Room validates the registered columns/keys/indexes; the native canonical proof also checks the hooks. */
val RISK_CONSENT_CALLBACK = object : RoomDatabase.Callback() {
    override fun onCreate(connection:SQLiteConnection) {
        for(table in listOf("risk_alert_consent_audit","risk_alert_consent")) {
            connection.prepare("SELECT count(*) FROM $table").use { check(it.step() && it.getLong(0)==0L) }
            connection.execSQL("DROP TABLE $table")
        }
        installConsentSchema(connection)
    }
}

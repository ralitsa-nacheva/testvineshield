package com.rncoding.testvineshield.core.data.local.database.migrations

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertJournalSchema
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertHistoryArchiveSchema

/** Room owns transaction/identity/version. Active encrypted15 uses the guarded pre-Room path. */
val MIGRATION_15_16 = object : Migration(15, 16) {
    override fun migrate(connection: SQLiteConnection) {
        (RiskAlertJournalSchema.statements + RiskAlertHistoryArchiveSchema.statements).forEach(connection::execSQL)
    }
}

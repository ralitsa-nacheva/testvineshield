package com.rncoding.testvineshield.core.data.local.database.migrations

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/** Same original rows and calendar dates, with one sighting per symptom per occurrence per day. */
val MIGRATION_14_15 = object : Migration(14,15) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""
            CREATE TABLE occurrence_symptom_cross_ref_new (
                occurrence_id INTEGER NOT NULL, symptom_id INTEGER NOT NULL, observed_at TEXT NOT NULL,
                severity TEXT NOT NULL, notes TEXT NOT NULL,
                PRIMARY KEY (occurrence_id,symptom_id,observed_at),
                FOREIGN KEY (occurrence_id) REFERENCES disease_occurrence(occurrence_id) ON DELETE CASCADE,
                FOREIGN KEY (symptom_id) REFERENCES symptom(symptom_id) ON DELETE RESTRICT
            )
        """.trimIndent())
        connection.execSQL("INSERT INTO occurrence_symptom_cross_ref_new SELECT occurrence_id,symptom_id,observed_at,severity,notes FROM occurrence_symptom_cross_ref")
        connection.execSQL("DROP TABLE occurrence_symptom_cross_ref")
        connection.execSQL("ALTER TABLE occurrence_symptom_cross_ref_new RENAME TO occurrence_symptom_cross_ref")
        connection.execSQL("CREATE INDEX index_occurrence_symptom_cross_ref_symptom_id ON occurrence_symptom_cross_ref(symptom_id)")
        connection.execSQL("CREATE INDEX index_occurrence_symptom_cross_ref_occurrence_id_observed_at ON occurrence_symptom_cross_ref(occurrence_id,observed_at)")
    }
}

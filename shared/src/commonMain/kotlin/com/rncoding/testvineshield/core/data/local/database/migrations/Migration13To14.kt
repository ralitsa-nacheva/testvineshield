package com.rncoding.testvineshield.core.data.local.database.migrations

import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

val MIGRATION_13_14 = object : Migration(13,14) {
    override fun migrate(connection: SQLiteConnection) { installLegacyOwnershipRule(connection) }
}
internal val LEGACY_CATALOGUE_CALLBACK = object : RoomDatabase.Callback() {
    override fun onCreate(connection: SQLiteConnection) { installLegacyOwnershipRule(connection) }
}
private fun installLegacyOwnershipRule(connection: SQLiteConnection) {
    connection.execSQL("DROP TRIGGER IF EXISTS disease_scope_immutable")
    connection.execSQL("DROP TRIGGER IF EXISTS symptom_scope_immutable")
    connection.execSQL("""
        CREATE TRIGGER disease_scope_immutable BEFORE UPDATE OF workspace_id, is_predefined ON disease
        WHEN NEW.is_predefined IS NOT OLD.is_predefined OR
          (NEW.workspace_id IS NOT OLD.workspace_id AND NOT (
            OLD.workspace_id IS NULL AND NEW.workspace_id IS NOT NULL AND OLD.is_predefined = 0
            AND (SELECT count(*) FROM user) = 1
            AND (SELECT count(*) FROM workspace) = 1
            AND EXISTS(SELECT 1 FROM workspace WHERE workspace_id = NEW.workspace_id
                AND owner_user_id = (SELECT user_id FROM user LIMIT 1))
          ))
        BEGIN SELECT RAISE(ABORT, 'Catalogue scope is immutable'); END
    """.trimIndent())
    connection.execSQL("""
        CREATE TRIGGER symptom_scope_immutable BEFORE UPDATE OF workspace_id, is_predefined ON symptom
        WHEN NEW.is_predefined IS NOT OLD.is_predefined OR
          (NEW.workspace_id IS NOT OLD.workspace_id AND NOT (
            OLD.workspace_id IS NULL AND NEW.workspace_id IS NOT NULL AND OLD.is_predefined = 0
            AND (SELECT count(*) FROM user) = 1
            AND (SELECT count(*) FROM workspace) = 1
            AND EXISTS(SELECT 1 FROM workspace WHERE workspace_id = NEW.workspace_id
                AND owner_user_id = (SELECT user_id FROM user LIMIT 1))
          ))
        BEGIN SELECT RAISE(ABORT, 'Catalogue scope is immutable'); END
    """.trimIndent())
}

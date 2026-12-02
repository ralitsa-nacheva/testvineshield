package com.rncoding.testvineshield.core.data.backup

import com.rncoding.testvineshield.core.domain.backup.*

internal object BackupPayloadFixture {
    fun snapshot(): OwnedBackupSnapshot {
        val tables = LegacyBackupTablePolicyV1.tables.map { spec ->
            val rows = if (spec.name == "vineyard") listOf(spec.columns.map { column -> when (column) {
                "vineyard_id" -> BackupValue.Integer(Long.MAX_VALUE)
                "user_id" -> BackupValue.Integer(1)
                "name" -> BackupValue.Text("Лозе 🌿 \"quote\"\nline\t\\")
                "size" -> BackupValue.Real(1.25)
                "longitude" -> BackupValue.Real(-0.0)
                else -> BackupValue.Null
            } }) else emptyList()
            BackupTable(spec.name, spec.columns, rows)
        }
        return OwnedBackupSnapshot(sourceRoomVersion = 12, sourceOwnerId = 1,
            capturedAtMillis = 123, tables = tables)
    }
}

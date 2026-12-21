package com.rncoding.testvineshield.core.data.backup

import com.rncoding.testvineshield.core.domain.backup.*

internal enum class BackupSnapshotFailure { Schema, Limit, MissingOwner, InvalidGraph, UnsupportedValue, UnresolvedCatalogueOwnership }
internal class BackupSnapshotException(val reason: BackupSnapshotFailure) :
    IllegalStateException("Backup snapshot rejected: ${reason.name}.")

internal fun snapshotCheck(condition: Boolean, reason: BackupSnapshotFailure) {
    if (!condition) throw BackupSnapshotException(reason)
}

/** Checks the captured graph, not arbitrary archive bytes. Import needs its own bounded parser. */
internal object BackupSnapshotValidation {
    fun validate(snapshot: OwnedBackupSnapshot, checkCancellation: () -> Unit = {}) {
        fun valid(condition: Boolean) = snapshotCheck(condition, BackupSnapshotFailure.InvalidGraph)
        val sourceSpecs = when {
            snapshot.payloadVersion == 1 && snapshot.sourceRoomVersion == 12 -> LegacyBackupTablePolicyV1.tables
            snapshot.payloadVersion == 2 && snapshot.sourceRoomVersion in 13..14 -> LegacyBackupTablePolicyV2.tables
            snapshot.payloadVersion == 3 && snapshot.sourceRoomVersion == 15 -> LegacyBackupTablePolicyV3.tables
            snapshot.payloadVersion == 4 && snapshot.sourceRoomVersion == 16 -> LegacyBackupTablePolicyV4.tables
            snapshot.payloadVersion == 5 && snapshot.sourceRoomVersion == 17 -> LegacyBackupTablePolicyV5.tables
            snapshot.payloadVersion == 6 && snapshot.sourceRoomVersion == 18 -> LegacyBackupTablePolicyV6.tables
            snapshot.payloadVersion == 7 && snapshot.sourceRoomVersion in 19..20 -> BackupTablePolicy.tables
            else -> { valid(false); emptyList() }
        }
        valid(snapshot.sourceOwnerId > 0)
        val specs = sourceSpecs.associateBy { it.name }
        valid(snapshot.tables.map { it.name }.toSet() == specs.keys && snapshot.tables.size == specs.size)
        val tables = snapshot.tables.associateBy { it.name }
        for (table in snapshot.tables) {
            checkCancellation()
            val spec = specs.getValue(table.name)
            valid(table.columns == spec.columns)
            val pkIndices = spec.primaryKey.map { table.columns.indexOf(it) }
            val seen = HashSet<List<BackupValue>>()
            for (row in table.rows) {
                checkCancellation()
                valid(row.size == table.columns.size)
                valid(row.none { it is BackupValue.Real && !it.value.isFinite() })
                val pk = pkIndices.map { row[it] }
                valid(pk.none { it == BackupValue.Null } && seen.add(pk))
            }
        }
        val indexes = mutableMapOf<Pair<String, String>, Set<BackupValue>>()
        fun index(tableName: String, column: String): Set<BackupValue> =
            indexes.getOrPut(tableName to column) {
                val table = tables.getValue(tableName)
                val i = table.columns.indexOf(column)
                valid(i >= 0)
                table.rows.mapTo(HashSet<BackupValue>()) { it[i] }
            }
        for (table in snapshot.tables) {
            checkCancellation()
            val spec = specs.getValue(table.name)
            for (ref in spec.references) {
                val column = table.columns.indexOf(ref.column)
                val target = index(ref.table, ref.targetColumn)
                valid(table.rows.all { it[column] == BackupValue.Null || it[column] in target })
            }
        }
        fun tableRows(name: String) = tables.getValue(name).let { table ->
            table.rows.map { row -> table.columns.zip(row).toMap() }
        }
        if (snapshot.payloadVersion >= 2) {
            val workspaces = tableRows("workspace")
            valid(workspaces.size == 1 && workspaces.all { it["owner_user_id"] == BackupValue.Integer(snapshot.sourceOwnerId) })
            val scopes = workspaces.map { it.getValue("workspace_id") }.toSet()
            for (name in listOf("disease", "symptom")) {
                valid(tableRows(name).all { row ->
                    val builtIn = row["is_predefined"] == BackupValue.Integer(1)
                    if (builtIn) row["workspace_id"] == BackupValue.Null
                    else row["is_predefined"] == BackupValue.Integer(0) && row["workspace_id"] in scopes
                })
            }
        }
        valid(tableRows("vineyard").all { it["user_id"] == BackupValue.Integer(snapshot.sourceOwnerId) })
        val blockVineyard = tableRows("block").associate { it.getValue("block_id") to it.getValue("vineyard_id") }
        // Independent foreign keys alone do not ensure that block and vineyard belong together.
        for (table in snapshot.tables.filter { "block_id" in it.columns && "vineyard_id" in it.columns }) {
            for (row in table.rows) {
                checkCancellation()
                val block = row[table.columns.indexOf("block_id")]
                if (block != BackupValue.Null) valid(blockVineyard[block] == row[table.columns.indexOf("vineyard_id")])
            }
        }
        val archiveBodies=mutableMapOf<Pair<Long,String>,String>()
        if(snapshot.payloadVersion>=4) for(row in tableRows("risk_alert_archive")) {
            checkCancellation()
            val body=(row["journal_payload"] as? BackupValue.Text)?.value
            valid(body!=null)
            val kinds=if(snapshot.payloadVersion==4) setOf(com.rncoding.testvineshield.core.data.disease_risk.alerts.InertRiskHistoryKind.JOURNAL) else if(snapshot.payloadVersion==5) setOf(com.rncoding.testvineshield.core.data.disease_risk.alerts.InertRiskHistoryKind.JOURNAL,com.rncoding.testvineshield.core.data.disease_risk.alerts.InertRiskHistoryKind.CONSENT) else if(snapshot.payloadVersion==6) com.rncoding.testvineshield.core.data.disease_risk.alerts.InertRiskHistoryKind.entries.toSet()-com.rncoding.testvineshield.core.data.disease_risk.alerts.InertRiskHistoryKind.INPUT_FAILURE else com.rncoding.testvineshield.core.data.disease_risk.alerts.InertRiskHistoryKind.entries.toSet()
            val origin=com.rncoding.testvineshield.core.data.disease_risk.alerts.InertRiskHistoryCodec.validate(checkNotNull(body),kinds)
            val previous=archiveBodies.put(origin.ownerId to origin.key,body)
            valid(previous==null || previous==body)
            valid(row["source_owner_id"]==BackupValue.Integer(origin.ownerId) && row["source_stream_key"]==BackupValue.Text(origin.key))
            valid((row["captured_at"] as? BackupValue.Integer)?.value?.let { it>=0 }==true)
        }
        val occurrenceVineyard = tableRows("disease_occurrence").associate {
            it.getValue("occurrence_id") to it.getValue("vineyard_id")
        }
        val activityVineyard = tableRows("activity").associate {
            it.getValue("activity_id") to it.getValue("vineyard_id")
        }
        for (row in tableRows("OccurrenceActivityCrossRef")) {
            valid(occurrenceVineyard[row["occurrence_id"]] == activityVineyard[row["activity_id"]])
        }
    }
}

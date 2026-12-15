package com.rncoding.testvineshield.core.data.backup

import com.rncoding.testvineshield.core.domain.backup.*
import kotlin.test.*

class WorkspaceBackupCompatibilityTest {
    private fun current() = OwnedBackupSnapshot(payloadVersion = 2, sourceRoomVersion = 13, sourceOwnerId = 1,
        capturedAtMillis = 100, tables = LegacyBackupTablePolicyV3.tables.map { spec ->
            BackupTable(spec.name, spec.columns, if (spec.name == "workspace")
                listOf(listOf(BackupValue.Integer(7), BackupValue.Integer(1))) else emptyList())
        })
    @Test fun legacyV1StillRoundTripsWithoutRelabelling() {
        val old = BackupPayloadFixture.snapshot()
        val bytes = BackupPayloadCodec.encode(old)
        try { assertEquals(old, BackupPayloadCodec.decode(bytes)) } finally { bytes.fill(0) }
    }
    @Test fun workspaceV2RoundTripsWithItsOwnContract() {
        val snapshot = current()
        val bytes = BackupPayloadCodec.encode(snapshot)
        try { assertEquals(snapshot, BackupPayloadCodec.decode(bytes)) } finally { bytes.fill(0) }
    }
    @Test fun versionPairsAndWorkspaceOwnerCannotBeForged() {
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(current().copy(payloadVersion = 1)) }
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(current().copy(sourceRoomVersion = 12)) }
        val wrongOwner = current().copy(tables = current().tables.map { table -> if (table.name != "workspace") table else
            table.copy(rows = listOf(listOf(BackupValue.Integer(7), BackupValue.Integer(2)))) })
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(wrongOwner) }
    }
    @Test fun unknownLegacyCustomCannotBeSmuggledIntoV2() {
        val snapshot = current().copy(tables = current().tables.map { table -> if (table.name != "disease") table else
            table.copy(rows = listOf(table.columns.map { column -> when(column) {
                "disease_id" -> BackupValue.Integer(10)
                "is_predefined" -> BackupValue.Integer(0)
                else -> BackupValue.Null
            } })) })
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(snapshot) }
    }

    @Test fun schema14UsesTheSameV2ColumnsWithoutRelabellingOlderSnapshots() {
        val snapshot = current().copy(sourceRoomVersion = 14)
        val bytes = BackupPayloadCodec.encode(snapshot)
        try { assertEquals(snapshot,BackupPayloadCodec.decode(bytes)) } finally { bytes.fill(0) }
    }

    @Test fun schema15PayloadThreeRoundTripsAndKeepsOlderPairsExplicit() {
        val snapshot = current().copy(payloadVersion = 3,sourceRoomVersion = 15)
        val bytes = BackupPayloadCodec.encode(snapshot)
        try { assertEquals(snapshot,BackupPayloadCodec.decode(bytes)) } finally { bytes.fill(0) }
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(snapshot.copy(payloadVersion = 2)) }
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(snapshot.copy(sourceRoomVersion = 14)) }
    }
    @Test fun onlyNewContractUsesTheDateAsPartOfSightingIdentity() {
        assertEquals(listOf("occurrence_id","symptom_id"),LegacyBackupTablePolicyV2.tables.single { it.name == "occurrence_symptom_cross_ref" }.primaryKey)
        assertEquals(listOf("occurrence_id","symptom_id","observed_at"),BackupTablePolicy.tables.single { it.name == "occurrence_symptom_cross_ref" }.primaryKey)
    }
}

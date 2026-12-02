package com.rncoding.testvineshield.core.data.backup

import com.rncoding.testvineshield.core.domain.backup.*
import kotlinx.serialization.json.Json
import kotlin.test.*

class BackupSnapshotValidationTest {
    private fun empty() = OwnedBackupSnapshot(sourceRoomVersion = 12, sourceOwnerId = 1,
        capturedAtMillis = 0, tables = LegacyBackupTablePolicyV1.tables.map { BackupTable(it.name, it.columns, emptyList()) })
    private fun add(snapshot: OwnedBackupSnapshot, name: String, values: Map<String, BackupValue>): OwnedBackupSnapshot =
        snapshot.copy(tables = snapshot.tables.map { table -> if (table.name != name) table else
            table.copy(rows = table.rows + listOf(table.columns.map { values[it] ?: BackupValue.Null })) })
    private fun integer(value: Long) = BackupValue.Integer(value)
    private fun vineyard(s: OwnedBackupSnapshot, id: Long = 10, owner: Long = 1) = add(s, "vineyard",
        mapOf("vineyard_id" to integer(id), "user_id" to integer(owner)))

    @Test fun allTablesAreClassifiedAndCredentialsExcluded() {
        assertEquals(25, LegacyBackupTablePolicyV1.tables.size)
        assertEquals(setOf("user", "security_settings"), LegacyBackupTablePolicyV1.excluded)
        assertTrue(LegacyBackupTablePolicyV1.tables.none { it.columns.any { c -> "password" in c || "salt" in c } })
        BackupSnapshotValidation.validate(empty())
    }
    @Test fun otherOwnerIsRejected() {
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(vineyard(empty(), owner = 2)) }
    }
    @Test fun missingTableOrUnexpectedColumnCannotPassSilently() {
        val snapshot = empty()
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(snapshot.copy(tables = snapshot.tables.drop(1))) }
        val first = snapshot.tables.first()
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(snapshot.copy(tables =
            listOf(first.copy(columns = first.columns + "unexpected")) + snapshot.tables.drop(1))) }
    }
    @Test fun duplicatedRecordOrMissingReferencedBlockIsRejected() {
        val withVineyard = vineyard(empty())
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(vineyard(withVineyard)) }
        val orphan = add(withVineyard, "harvest", mapOf("harvest_id" to integer(1), "block_id" to integer(999)))
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(orphan) }
    }
    @Test fun crossVineyardBlockReferenceIsRejectedEvenWhenBothAreOwned() {
        var snapshot = vineyard(vineyard(empty()), id = 20)
        snapshot = add(snapshot, "block", mapOf("block_id" to integer(5), "vineyard_id" to integer(20)))
        snapshot = add(snapshot, "activity", mapOf("activity_id" to integer(8), "vineyard_id" to integer(10), "block_id" to integer(5)))
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(snapshot) }
        var treatment = vineyard(vineyard(empty()), id = 20)
        treatment = add(treatment, "disease", mapOf("disease_id" to integer(1)))
        treatment = add(treatment, "disease_occurrence", mapOf("occurrence_id" to integer(13),
            "disease_id" to integer(1), "vineyard_id" to integer(10)))
        treatment = add(treatment, "activity", mapOf("activity_id" to integer(12), "vineyard_id" to integer(20)))
        treatment = add(treatment, "OccurrenceActivityCrossRef", mapOf("occurrence_id" to integer(13), "activity_id" to integer(12)))
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(treatment) }
    }
    @Test fun sourceIntegerTextNullAndFractionalValuesRoundTripWithoutCoercion() {
        var snapshot = vineyard(empty())
        snapshot = add(snapshot, "block", mapOf("block_id" to integer(Long.MAX_VALUE), "vineyard_id" to integer(10),
            "name" to BackupValue.Text("Лозе 🌿"), "area" to BackupValue.Real(1.25)))
        BackupSnapshotValidation.validate(snapshot)
        val text = Json.encodeToString(snapshot)
        assertEquals(snapshot, Json.decodeFromString<OwnedBackupSnapshot>(text))
    }
    @Test fun nonFiniteValuesAndUnexpectedPayloadVersionsAreRejected() {
        val bad = add(empty(), "disease", mapOf("disease_id" to integer(1), "name" to BackupValue.Real(Double.NaN)))
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(bad) }
        assertFailsWith<BackupSnapshotException> { BackupSnapshotValidation.validate(empty().copy(payloadVersion = 2)) }
    }
}

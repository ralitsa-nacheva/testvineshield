package com.rncoding.testvineshield.core.data.backup

import com.rncoding.testvineshield.core.domain.backup.*
import kotlin.test.*

class BackupImportValidationTest {
    private fun snapshot(version: Int = 3): OwnedBackupSnapshot {
        val policy=when(version) { 1 -> LegacyBackupTablePolicyV1.tables; 2 -> LegacyBackupTablePolicyV2.tables; 3 -> LegacyBackupTablePolicyV3.tables; else -> BackupTablePolicy.tables }
        val content=mapOf(
            "workspace" to mapOf("workspace_id" to n(9), "owner_user_id" to n(1)),
            "vineyard" to mapOf("vineyard_id" to n(10), "user_id" to n(1), "name" to t("Лозе 🌿"), "size" to d(1.0),
                "country" to t("BG"), "city" to t(""), "latitude" to d(42.7), "longitude" to d(23.3), "time_zone" to t("Europe/Sofia"),
                "sort_order" to n(0), "created_at" to t("2026-12-01"), "updated_at" to t("2026-12-01")),
            "weather_source" to mapOf("vineyard_id" to n(10), "generation" to t("original-generation")),
            "disease" to mapOf("disease_id" to n(20), "code" to t("private-code"), "name" to t("Custom disease"),
                "description" to t(""), "vectors" to t(""), "factors" to t(""), "treatment_suggestion" to t(""), "is_predefined" to n(0), "workspace_id" to n(9))
        )
        return OwnedBackupSnapshot(version, when(version) { 1 -> 12; 2 -> 14; 3 -> 15; else -> 16 }, 1, 100,
            policy.map { spec -> BackupTable(spec.name, spec.columns, content[spec.name]?.let { row -> listOf(spec.columns.map { row[it] ?: BackupValue.Null }) } ?: emptyList()) })
    }
    private fun change(s: OwnedBackupSnapshot, table: String, column: String, value: BackupValue) = s.copy(tables=s.tables.map {
        if(it.name!=table) it else it.copy(rows=it.rows.map { row -> row.toMutableList().also { values -> values[it.columns.indexOf(column)]=value } })
    })
    private fun rejected(s: OwnedBackupSnapshot) { assertFails { BackupImportValidation.validate(s) } }
    @Test fun allSupportedVersionsHaveExplicitLogicalMigration() {
        for(v in 1..4) { val data=BackupImportValidation.validate(snapshot(v)); assertEquals(1,data.preview.vineyardCount); assertEquals(v==1,data.legacy) }
    }
    @Test fun unknownVersionAndSchemaPairIsRejected() { rejected(snapshot().copy(sourceRoomVersion=16)); rejected(snapshot().copy(payloadVersion=99)) }
    @Test fun wrongScalarTypeIsNotCoerced() { rejected(change(snapshot(),"vineyard","size",t("1.0"))); rejected(change(snapshot(),"vineyard","user_id",d(1.0))) }
    @Test fun requiredNullAndOutOfRangeIntegerAreRejected() { rejected(change(snapshot(),"vineyard","name",BackupValue.Null)); rejected(change(snapshot(),"vineyard","sort_order",n(Long.MAX_VALUE))) }
    @Test fun dateZoneCoordinatesAndUnitsAreStrict() {
        for((column,value) in listOf("created_at" to t("2026-02-30"), "time_zone" to t("Invalid/Zone"), "latitude" to d(91.0), "size_unit" to t("unrecognized-unit"))) rejected(change(snapshot(),"vineyard",column,value))
    }
    @Test fun predefinedFlagCannotBeForged() { rejected(change(change(snapshot(),"disease","is_predefined",n(1)),"disease","workspace_id",BackupValue.Null)) }
    @Test fun sourceAccountCannotBeChangedToClaimAnotherOwner() { rejected(snapshot().copy(sourceOwnerId=2)) }
    @Test fun missingAutomaticProvenanceIsNotInvented() { rejected(snapshot().copy(tables=snapshot().tables.map { if(it.name=="weather_source") it.copy(rows=emptyList()) else it })) }
    @Test fun stringsStayDataAndUnknownUnitsStayUnspecified() {
        val data=BackupImportValidation.validate(change(snapshot(),"vineyard","name",t("'); DROP TABLE user; --")))
        assertEquals("'); DROP TABLE user; --",data.rows.getValue("vineyard").single().text("name"))
        assertEquals(BackupValue.Null,data.rows.getValue("vineyard").single()["size_unit"])
    }
    @Test fun cooperativeCancellationIsNotSwallowedByValidator() {
        var calls=0
        assertFailsWith<kotlinx.coroutines.CancellationException> { BackupImportValidation.validate(snapshot()) { if(++calls==2) throw kotlinx.coroutines.CancellationException("Test cancellation", null) } }
    }
    private fun n(value: Long)=BackupValue.Integer(value)
    private fun t(value: String)=BackupValue.Text(value)
    private fun d(value: Double)=BackupValue.Real(value)
}

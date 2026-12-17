package com.rncoding.testvineshield.core.data.backup

import com.rncoding.testvineshield.core.domain.backup.*
import kotlin.test.*

class BackupImportValidationTest {
    private fun snapshot(version: Int = 3): OwnedBackupSnapshot {
        val policy=when(version) { 1 -> LegacyBackupTablePolicyV1.tables; 2 -> LegacyBackupTablePolicyV2.tables; 3 -> LegacyBackupTablePolicyV3.tables; 4 -> LegacyBackupTablePolicyV4.tables; 5 -> LegacyBackupTablePolicyV5.tables; else -> BackupTablePolicy.tables }
        val content=mapOf(
            "workspace" to mapOf("workspace_id" to n(9), "owner_user_id" to n(1)),
            "vineyard" to mapOf("vineyard_id" to n(10), "user_id" to n(1), "name" to t("Лозе 🌿"), "size" to d(1.0),
                "country" to t("BG"), "city" to t(""), "latitude" to d(42.7), "longitude" to d(23.3), "time_zone" to t("Europe/Sofia"),
                "sort_order" to n(0), "created_at" to t("2026-12-01"), "updated_at" to t("2026-12-01")),
            "weather_source" to mapOf("vineyard_id" to n(10), "generation" to t("original-generation")),
            "disease" to mapOf("disease_id" to n(20), "code" to t("private-code"), "name" to t("Custom disease"),
                "description" to t(""), "vectors" to t(""), "factors" to t(""), "treatment_suggestion" to t(""), "is_predefined" to n(0), "workspace_id" to n(9))
        )
        return OwnedBackupSnapshot(version, when(version) { 1 -> 12; 2 -> 14; 3 -> 15; 4 -> 16; 5 -> 17; else -> 18 }, 1, 100,
            policy.map { spec -> BackupTable(spec.name, spec.columns, content[spec.name]?.let { row -> listOf(spec.columns.map { row[it] ?: BackupValue.Null }) } ?: emptyList()) })
    }
    private fun change(s: OwnedBackupSnapshot, table: String, column: String, value: BackupValue) = s.copy(tables=s.tables.map {
        if(it.name!=table) it else it.copy(rows=it.rows.map { row -> row.toMutableList().also { values -> values[it.columns.indexOf(column)]=value } })
    })
    private fun rejected(s: OwnedBackupSnapshot) { assertFails { BackupImportValidation.validate(s) } }
    @Test fun allSupportedVersionsHaveExplicitLogicalMigration() {
        for(v in 1..6) { val data=BackupImportValidation.validate(snapshot(v)); assertEquals(1,data.preview.vineyardCount); assertEquals(v==1,data.legacy) }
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
    private fun consentSnapshot():OwnedBackupSnapshot {
        val row=listOf("887","200","300","400","DOWNY_MILDEW_SECONDARY","1","1","2026-12-01","model-v1","risk-alert-consent-v1","991","100","USER_DECISION")
        val body=com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskConsentHistoryCodec.encode(row,listOf(row))
        val key=com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskConsentHistoryCodec.validate(body).key
        return snapshot(5).let {source ->source.copy(tables=source.tables.map {table ->when(table.name) {
            "block" ->table.copy(rows=listOf(table.columns.map {column ->when(column) {"block_id" ->n(30);"vineyard_id" ->n(10);"name" ->t("Block");"vine_variety","color","root_stock" ->t("");else ->BackupValue.Null}}))
            "risk_alert_archive" ->table.copy(rows=listOf(listOf(n(1),n(10),n(30),n(20),n(887),t(key),n(123),t(body))))
            else ->table
        }})}
    }
    @Test fun v5ImportKeepsConsentAsInertArchiveAndForeignActor() {
        val result=BackupImportValidation.validate(consentSnapshot())
        assertFalse("risk_alert_consent" in result.rows)
        assertTrue(result.rows.getValue("risk_alert_archive").single().text("journal_payload").contains("991"))
    }
    @Test fun v4ImportStillRejectsConsentHistory() {rejected(consentSnapshot().copy(payloadVersion=4,sourceRoomVersion=16))}
    @Test fun consentOriginCannotBeRewrittenByOuterArchiveMetadata() {rejected(change(consentSnapshot(),"risk_alert_archive","source_owner_id",n(1)))}
    @Test fun v6ImportsAttemptsOnlyIntoInertArchive() {
        val input=com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskInput(400,200,300,"UTC",listOf(com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskWeatherPoint(0,20.0,null,null,null,null,null,null,null)),emptyList(),com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskHostContext(null,null,emptyList()),kotlinx.datetime.LocalDate(1970,1,1))
        val body=com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAttemptHistoryCodec.encode(listOf("00000000-0000-0000-0000-000000000001","887","200","300","400","DOWNY_MILDEW_SECONDARY","model-v1","risk-alert-consent-v1","1","3600002","3600001","0","3600000",com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskCapturedInputCodec.encode(input),"risk-input-source-v2;fixture",null,null,"1","CAPTURED",null,null))
        val key=com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAttemptHistoryCodec.validate(body).key
        val source=consentSnapshot().copy(payloadVersion=6,sourceRoomVersion=18)
        val updated=source.copy(tables=source.tables.map {table ->if(table.name!="risk_alert_archive")table else table.copy(rows=table.rows.map {row ->row.toMutableList().also {it[5]=t(key);it[7]=t(body)}})})
        val result=BackupImportValidation.validate(updated)
        assertFalse("risk_alert_attempt" in result.rows);assertEquals(body,result.rows.getValue("risk_alert_archive").single().text("journal_payload"))
        rejected(updated.copy(payloadVersion=5,sourceRoomVersion=17))
    }
    private fun n(value: Long)=BackupValue.Integer(value)
    private fun t(value: String)=BackupValue.Text(value)
    private fun d(value: Double)=BackupValue.Real(value)
}

package com.rncoding.testvineshield.core.data.backup

import com.rncoding.testvineshield.core.domain.backup.*
import com.rncoding.testvineshield.core.data.disease_risk.alerts.*
import kotlin.test.*

class ConsentBackupCompatibilityTest {
    private fun body(at:String="100"):String {
        val row=listOf("887","20","30","40","DOWNY_MILDEW_SECONDARY","1","1","2026-12-01","model-v1","risk-alert-consent-v1","991",at,"USER_DECISION")
        return RiskConsentHistoryCodec.encode(row,listOf(row))
    }
    private fun snapshot(payload:Int=5,room:Int=17,bodies:List<String> = listOf(body())):OwnedBackupSnapshot {
        fun i(n:Long)=BackupValue.Integer(n)
        val data=mapOf(
            "workspace" to listOf(mapOf("workspace_id" to i(7),"owner_user_id" to i(1))),
            "vineyard" to listOf(mapOf("vineyard_id" to i(2),"user_id" to i(1))),
            "block" to listOf(mapOf("block_id" to i(3),"vineyard_id" to i(2))),
            "disease" to listOf(mapOf("disease_id" to i(4),"is_predefined" to i(1)))
        )
        val tables=BackupTablePolicy.tables.map {spec ->
            val rows=if(spec.name=="risk_alert_archive") bodies.mapIndexed {index,body ->
                // Destination aliases deliberately differ from every origin ID, including actor.
                listOf(i(index.toLong()+1),i(2),i(3),i(4),i(887),BackupValue.Text(InertRiskHistoryCodec.validate(body,InertRiskHistoryKind.entries.toSet()).key),i(123),BackupValue.Text(body))
            } else data[spec.name].orEmpty().map {values ->spec.columns.map {values[it] ?: BackupValue.Null}}
            BackupTable(spec.name,spec.columns,rows)
        }
        return OwnedBackupSnapshot(payloadVersion=payload,sourceRoomVersion=room,sourceOwnerId=1,capturedAtMillis=123,tables=tables)
    }
    @Test fun v5PreservesForeignOriginActorAndLocalAliases() {BackupSnapshotValidation.validate(snapshot());assertTrue(body().contains("991"))}
    @Test fun v5RoundTripsCanonicalHistory() {val s=snapshot();assertEquals(s,BackupPayloadCodec.decode(BackupPayloadCodec.encode(s)))}
    @Test fun v4RejectsConsentHistory() {assertFails {BackupSnapshotValidation.validate(snapshot(4,16))}}
    @Test fun v4WithoutNewHistoryStillRoundTrips() {val s=snapshot(4,16,emptyList());assertEquals(s,BackupPayloadCodec.decode(BackupPayloadCodec.encode(s)))}
    @Test fun v5CannotClaimRoom16() {assertFails {BackupSnapshotValidation.validate(snapshot(5,16))}}
    @Test fun v4CannotClaimRoom17() {assertFails {BackupSnapshotValidation.validate(snapshot(4,17,emptyList()))}}
    @Test fun conflictingBodiesForSameOriginKeyFail() {assertFails {BackupSnapshotValidation.validate(snapshot(bodies=listOf(body(),body("101"))))}}
    @Test fun identicalRepeatedHistoryIsPreserved() {BackupSnapshotValidation.validate(snapshot(bodies=listOf(body(),body())))}
    @Test fun liveConsentTablesNeverAppearInPortablePolicy() {assertTrue(setOf("risk_alert_consent","risk_alert_consent_audit").all {it in BackupTablePolicy.excluded && BackupTablePolicy.tables.none {s ->s.name==it}})}
    @Test fun reviewedV4GraphIsFrozenAndCurrentGraphIsCompatible() {assertEquals(16,LegacyBackupTablePolicyV4.ROOM_VERSION);assertEquals(20,BackupTablePolicy.ROOM_VERSION);assertEquals(LegacyBackupTablePolicyV4.tables,BackupTablePolicy.tables)}
    private fun attemptBody():String {
        val input=com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskInput(40,20,30,"UTC",listOf(com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskWeatherPoint(0,20.0,null,null,null,null,null,null,null)),emptyList(),com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskHostContext(null,null,emptyList()),kotlinx.datetime.LocalDate(1970,1,1))
        return RiskAttemptHistoryCodec.encode(listOf("00000000-0000-0000-0000-000000000001","887","20","30","40","DOWNY_MILDEW_SECONDARY","model-v1","risk-alert-consent-v1","1","3600002","3600001","0","3600000",RiskCapturedInputCodec.encode(input),"risk-input-source-v2;fixture",null,null,"1","CAPTURED",null,null))
    }
    @Test fun v6AttemptHistoryRoundTripsWithOriginIds() {val value=snapshot(6,18,listOf(attemptBody()));assertEquals(value,BackupPayloadCodec.decode(BackupPayloadCodec.encode(value)))}
    @Test fun v5CannotImportAttemptHistory() {assertFails {BackupSnapshotValidation.validate(snapshot(5,17,listOf(attemptBody())))}}
    @Test fun v6CannotClaimRoom17() {assertFails {BackupSnapshotValidation.validate(snapshot(6,17,emptyList()))}}
    @Test fun frozenV5PolicyRemainsSchema17() {assertEquals(17,LegacyBackupTablePolicyV5.ROOM_VERSION);assertEquals(LegacyBackupTablePolicyV5.tables,BackupTablePolicy.tables)}
    private fun failureBody()=RiskInputFailureHistoryCodec.encode(listOf("00000000-0000-0000-0000-000000000001","887","20","30","40","DOWNY_MILDEW_SECONDARY","model-v1","risk-alert-consent-v1","100","101","WEATHER_UNAVAILABLE",null,null,"risk-input-source-v2;fixture",null,null,"887","PROTECTED"))
    @Test fun v7Schema20FailureHistoryRoundTrips() {val s=snapshot(7,20,listOf(failureBody()));assertEquals(s,BackupPayloadCodec.decode(BackupPayloadCodec.encode(s)))}
    @Test fun v7Schema21IsNotAccepted() {assertFails {BackupPayloadCodec.decode(BackupPayloadCodec.encode(snapshot(7,21,listOf(failureBody()))))}}
    @Test fun v7FailureHistoryRoundTripsWithOriginalOwner() {val s=snapshot(7,19,listOf(failureBody()));assertEquals(s,BackupPayloadCodec.decode(BackupPayloadCodec.encode(s)))}
    @Test fun v6RejectsFailureHistory() {assertFails {BackupSnapshotValidation.validate(snapshot(6,18,listOf(failureBody())))}}
    @Test fun v7CannotClaimRoom18() {assertFails {BackupSnapshotValidation.validate(snapshot(7,18,emptyList()))}}
    @Test fun frozenV6GraphIsUnchanged() {assertEquals(18,LegacyBackupTablePolicyV6.ROOM_VERSION);assertEquals(LegacyBackupTablePolicyV6.tables,BackupTablePolicy.tables);assertTrue("risk_input_failure" in BackupTablePolicy.excluded)}

}

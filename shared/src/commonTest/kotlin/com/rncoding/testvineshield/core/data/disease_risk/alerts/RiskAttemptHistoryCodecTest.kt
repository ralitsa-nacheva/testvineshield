package com.rncoding.testvineshield.core.data.disease_risk.alerts
import com.rncoding.testvineshield.core.domain.disease_risk.*
import kotlinx.datetime.LocalDate
import kotlin.test.*

class RiskAttemptHistoryCodecTest {
 private fun row():List<String?> {
  val input=DiseaseRiskInput(4,2,3,"UTC",listOf(DiseaseRiskWeatherPoint(0,20.0,null,null,null,null,null,null,null)),emptyList(),DiseaseRiskHostContext(null,null,emptyList()),LocalDate(1970,1,1))
  return listOf("00000000-0000-0000-0000-000000000001","1","2","3","4","DOWNY_MILDEW_SECONDARY","model-v1","risk-alert-consent-v1","1","3600002","3600001","0","3600000",RiskCapturedInputCodec.encode(input),"risk-input-source-v2;fixture",null,null,"1","CAPTURED",null,null)
 }
 private fun changed(index:Int,value:String?)=row().toMutableList().also {it[index]=value}
 @Test fun capturedOriginAndAllCellsRoundTrip() {val r=row();val b=RiskAttemptHistoryCodec.encode(r);assertEquals(r,RiskAttemptHistoryCodec.cells(b));assertEquals(1L,RiskAttemptHistoryCodec.validate(b).ownerId)}
 @Test fun terminalRevisionHasDistinctOriginKey() {val terminal=row().toMutableList().also {it[17]="2";it[18]="INTERRUPTED";it[19]="3600003"};assertNotEquals(RiskAttemptHistoryCodec.validate(RiskAttemptHistoryCodec.encode(row())).key,RiskAttemptHistoryCodec.validate(RiskAttemptHistoryCodec.encode(terminal)).key)}
 @Test fun missingTerminalTimeIsRejected() {val r=changed(18,"COMMITTED").toMutableList().also {it[17]="2"};assertFails {RiskAttemptHistoryCodec.encode(r)}}
 @Test fun capturedRecordCannotHaveEvaluation() {assertFails {RiskAttemptHistoryCodec.encode(changed(20,"99"))}}
 @Test fun interruptedRecordCannotHaveEvaluation() {val r=row().toMutableList().also {it[17]="2";it[18]="INTERRUPTED";it[19]="3600003";it[20]="99"};assertFails {RiskAttemptHistoryCodec.encode(r)}}
 @Test fun removedEvaluationReferenceCanRemainInCommittedHistory() {val r=row().toMutableList().also {it[17]="2";it[18]="COMMITTED";it[19]="3600003"};RiskAttemptHistoryCodec.encode(r)}
 @Test fun inputScopeCannotBeRelabelled() {assertFails {RiskAttemptHistoryCodec.encode(changed(2,"99"))}}
 @Test fun windowMustMatchCapturedInput() {assertFails {RiskAttemptHistoryCodec.encode(changed(12,"3600001"))}}
 @Test fun incompletePreviousStatePairIsRejected() {assertFails {RiskAttemptHistoryCodec.encode(changed(15,"state"))}}
 @Test fun previousStateTextRemainsOriginal() {val r=row().toMutableList().also {it[15]="state-v1";it[16]="before\u0000after 🌿"};assertEquals(r,RiskAttemptHistoryCodec.cells(RiskAttemptHistoryCodec.encode(r)))}
 @Test fun noncanonicalIntegerIsRejected() {assertFails {RiskAttemptHistoryCodec.encode(changed(1,"01"))}}
 @Test fun zeroConsentRevisionIsRejected() {assertFails {RiskAttemptHistoryCodec.encode(changed(8,"0"))}}
 @Test fun badCaptureKeyIsRejected() {assertFails {RiskAttemptHistoryCodec.encode(changed(0,"untrusted key"))}}
 @Test fun unsupportedModelTypeIsRejected() {assertFails {RiskAttemptHistoryCodec.encode(changed(5,"UNKNOWN"))}}
 @Test fun sourceStampNamespaceMustBeKnown() {assertFails {RiskAttemptHistoryCodec.encode(changed(14,"not-a-source-stamp"))}}
 @Test fun oversizedSourceIsRejected() {assertFails {RiskAttemptHistoryCodec.encode(changed(14,"x".repeat(RiskAttemptHistoryCodec.MAX_BYTES+1)))}}
 @Test fun deepPayloadIsRejectedBeforeParsing() {assertFails {RiskAttemptHistoryCodec.validate("[".repeat(10000)+"]".repeat(10000))}}
 @Test fun unknownArchiveKindIsRejected() {assertFails {RiskAttemptHistoryCodec.validate(RiskAttemptHistoryCodec.encode(row()).replace("ATTEMPT_HISTORY","OTHER"))}}
 @Test fun explicitKindGateRejectsAttemptForPayload5Kinds() {val b=RiskAttemptHistoryCodec.encode(row());assertFails {InertRiskHistoryCodec.validate(b,setOf(InertRiskHistoryKind.JOURNAL,InertRiskHistoryKind.CONSENT))};assertEquals(InertRiskHistoryKind.ATTEMPT,InertRiskHistoryCodec.validate(b,setOf(InertRiskHistoryKind.ATTEMPT)).kind)}
 @Test fun whitespaceVariantIsRejected() {assertFails {RiskAttemptHistoryCodec.validate(" "+RiskAttemptHistoryCodec.encode(row()))}}
}

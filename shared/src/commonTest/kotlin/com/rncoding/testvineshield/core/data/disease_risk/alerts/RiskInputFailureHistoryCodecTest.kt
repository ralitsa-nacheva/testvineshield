package com.rncoding.testvineshield.core.data.disease_risk.alerts
import kotlin.test.*
class RiskInputFailureHistoryCodecTest {
 private fun row()=mutableListOf<String?>("00000000-0000-0000-0000-000000000001","1","2","3","4","DOWNY_MILDEW_SECONDARY","model-v1","risk-alert-consent-v1","100","101","WEATHER_UNAVAILABLE",null,null,"risk-input-source-v2;fixture",null,null,"1","PROTECTED")
 private fun reject(change:(MutableList<String?>)->Unit) {assertFails {RiskInputFailureHistoryCodec.encode(row().also(change))}}
 @Test fun canonicalRoundTrip() {val r=row();assertEquals(r,RiskInputFailureHistoryCodec.cells(RiskInputFailureHistoryCodec.encode(r)))}
 @Test fun unknownWindowStaysAbsent() {assertNull(RiskInputFailureHistoryCodec.cells(RiskInputFailureHistoryCodec.encode(row()))[11])}
 @Test fun actualWindowIsPreserved() {val r=row().also {it[11]="0";it[12]="100"};assertEquals(r,RiskInputFailureHistoryCodec.cells(RiskInputFailureHistoryCodec.encode(r)))}
 @Test fun oneWindowEndpointRejected()=reject {it[11]="0"}
 @Test fun futureWindowRejected()=reject {it[11]="0";it[12]="102"}
 @Test fun backwardsTimeRejected()=reject {it[9]="99"}
 @Test fun mismatchedActorRejected()=reject {it[16]="9"}
 @Test fun unknownReasonRejected()=reject {it[10]="secret exception"}
 @Test fun unknownEffectRejected()=reject {it[17]="COMPLETED"}
 @Test fun malformedSourceRejected()=reject {it[13]="arbitrary"}
 @Test fun rawInvalidPreviousStateIsPreserved() {val r=row().also {it[14]="old";it[15]="{not-json\u0000🌿"};assertEquals(r,RiskInputFailureHistoryCodec.cells(RiskInputFailureHistoryCodec.encode(r)))}
 @Test fun unpairedPreviousStateRejected()=reject {it[14]="old"}
 @Test fun oversizedSourceRejected()=reject {it[13]="risk-input-source-v2;"+"x".repeat(1048576)}
 @Test fun nonCanonicalNumberRejected()=reject {it[1]="01"}
 @Test fun malformedUuidRejected()=reject {it[0]="invented"}
 @Test fun oldPayloadKindSetRejectsReceipt() {assertFails {InertRiskHistoryCodec.validate(RiskInputFailureHistoryCodec.encode(row()),setOf(InertRiskHistoryKind.JOURNAL,InertRiskHistoryKind.CONSENT,InertRiskHistoryKind.ATTEMPT))}}
}

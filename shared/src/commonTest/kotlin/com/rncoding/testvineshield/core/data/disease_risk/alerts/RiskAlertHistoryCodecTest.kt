package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.alerts.*
import kotlinx.serialization.json.*
import kotlin.test.*

class RiskAlertHistoryCodecTest {
    private fun body():String {
        val a=assess(evidence());val e=checkNotNull(active().episode);val key=a.evidence.scope.canonicalKey
        return RiskAlertHistoryCodec.encode(listOf(key,"1","2","3","4","1",a.canonicalKey,RiskAlertJournalCodec.encodeState(active())),
            listOf(listOf(key,a.canonicalKey,a.evidence.canonicalKey,a.evidence.inputFingerprint,"0","86400000",RiskAlertJournalCodec.encodeAssessment(a),"input\u0000🌿",null)),
            listOf(listOf(key,"1","1",e.status.name,RiskAlertJournalCodec.encodeEpisode(e))),listOf(listOf("1",key,"99","123","CREATED",a.canonicalKey,"1")))
    }
    private fun alter(name:String,change:(JsonElement)->JsonElement):String {
        val map=Json.parseToJsonElement(body()).jsonObject.toMutableMap();map[name]=change(map.getValue(name));return JsonObject(map).toString()
    }
    @Test fun originAndCanonicalBodySurviveWithoutLocalActorAccount() {
        val text=body();val origin=RiskAlertHistoryCodec.validate(text)
        assertEquals(1L,origin.ownerId);assertEquals(alertScope().canonicalKey,origin.streamKey)
        assertTrue(text.contains("input\\u0000"))
    }
    @Test fun missingLatestReceiptIsRejected() { assertFails { RiskAlertHistoryCodec.validate(alter("receipts") { JsonArray(emptyList()) }) } }
    @Test fun missingCurrentEpisodeIsRejected() { assertFails { RiskAlertHistoryCodec.validate(alter("episodes") { JsonArray(emptyList()) }) } }
    @Test fun auditCannotReferenceUnknownReceipt() {
        val text=alter("audit") { rows -> JsonArray(rows.jsonArray.map { row -> JsonArray(row.jsonArray.mapIndexed { i,v -> if(i==5) JsonPrimitive("unknown") else v }) }) }
        assertFails { RiskAlertHistoryCodec.validate(text) }
    }
    @Test fun futureAuditRevisionIsRejected() {
        val text=alter("audit") { rows -> JsonArray(rows.jsonArray.map { row -> JsonArray(row.jsonArray.mapIndexed { i,v -> if(i==6) JsonPrimitive("2") else v }) }) }
        assertFails { RiskAlertHistoryCodec.validate(text) }
    }
    @Test fun copiedStreamOwnerCannotBeRetargeted() {
        val text=alter("stream") { row -> JsonArray(row.jsonArray.mapIndexed { i,v -> if(i==1) JsonPrimitive("99") else v }) }
        assertFails { RiskAlertHistoryCodec.validate(text) }
    }
    @Test fun emptyAuditAndDuplicateRowsAreRejected() {
        assertFails { RiskAlertHistoryCodec.validate(alter("audit") { JsonArray(emptyList()) }) }
        assertFails { RiskAlertHistoryCodec.validate(alter("receipts") { JsonArray(it.jsonArray+it.jsonArray) }) }
    }
    @Test fun untrustedNestingSizeAndUnknownFieldsAreRejected() {
        assertFails { RiskAlertHistoryCodec.validate("[".repeat(9)+"]".repeat(9)) }
        assertFails { RiskAlertHistoryCodec.validate("x".repeat(RiskAlertHistoryCodec.MAX_BYTES+1)) }
        assertFails { RiskAlertHistoryCodec.validate(body().replace("\"audit\":","\"unknown\":")) }
    }
    @Test fun duplicateKeysAndNoncanonicalFormsAreRejected() {
        assertFails { RiskAlertHistoryCodec.validate(body().replaceFirst("{","{\"version\":1,")) }
        assertFails { RiskAlertHistoryCodec.validate(body()+" ") }
    }
}

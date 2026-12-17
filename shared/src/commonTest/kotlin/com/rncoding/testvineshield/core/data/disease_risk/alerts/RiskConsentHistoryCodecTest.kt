package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.alerts.*
import kotlinx.serialization.json.*
import kotlin.test.*

class RiskConsentHistoryCodecTest {
    private fun decision(revision:String="1",enabled:String="1",actor:String?="99",action:String="USER_DECISION")=
        listOf("1","2","3","4","DOWNY_MILDEW_SECONDARY",revision,enabled,"2026-12-01","model-v1","risk-alert-consent-v1",actor,"100",action)
    private fun body()=RiskConsentHistoryCodec.encode(decision(),listOf(decision()))
    private fun change(name:String,index:Int,value:JsonElement):String {
        val root=Json.parseToJsonElement(body()).jsonObject.toMutableMap()
        root[name]=if(name=="consent") JsonArray(root.getValue(name).jsonArray.mapIndexed {i,v -> if(i==index)value else v})
            else JsonArray(root.getValue(name).jsonArray.map {r -> JsonArray(r.jsonArray.mapIndexed {i,v -> if(i==index)value else v})})
        return JsonObject(root).toString()
    }
    @Test fun originScopeAndForeignActorSurviveAsInertMetadata() {
        val text=body();val origin=RiskConsentHistoryCodec.validate(text)
        assertEquals(1L,origin.ownerId);assertEquals(2L,origin.vineyardId);assertEquals(3L,origin.blockId);assertEquals(4L,origin.diseaseId);assertEquals(1L,origin.revision)
        assertTrue(text.contains("\"99\""));assertTrue(text.contains("CONSENT_HISTORY"))
    }
    @Test fun systemRevocationRetainsNullActorAndReason() {
        val off=decision("2","0",null,"MONITORING_CHANGED")
        val text=RiskConsentHistoryCodec.encode(off,listOf(decision(),off));assertEquals(2L,RiskConsentHistoryCodec.validate(text).revision)
        assertTrue(text.contains("null"));assertTrue(text.contains("MONITORING_CHANGED"))
    }
    @Test fun repeatedEncodingIsCanonicalAndStable() {assertEquals(body(),body());assertEquals(RiskConsentHistoryCodec.validate(body()).key,RiskConsentHistoryCodec.validate(body()).key)}
    @Test fun contentRecipeCanChangeBetweenExplicitDecisions() {
        val newer=decision("2").toMutableList().also {it[8]="model-v2";it[7]="2026-12-02"}
        assertEquals(2L,RiskConsentHistoryCodec.validate(RiskConsentHistoryCodec.encode(newer,listOf(decision(),newer))).revision)
    }
    @Test fun ownerRetargetWithoutMatchingAuditIsRejected() {assertFails {RiskConsentHistoryCodec.validate(change("consent",0,JsonPrimitive("9")))}}
    @Test fun crossScopeAuditIsRejected() {assertFails {RiskConsentHistoryCodec.validate(change("audit",2,JsonPrimitive("99")))}}
    @Test fun missingAuditIsRejected() {assertFails {RiskConsentHistoryCodec.encode(decision(),emptyList())}}
    @Test fun missingRevisionIsRejected() {assertFails {RiskConsentHistoryCodec.encode(decision("3"),listOf(decision(),decision("3")))}}
    @Test fun duplicateRevisionIsRejected() {assertFails {RiskConsentHistoryCodec.encode(decision(),listOf(decision(),decision()))}}
    @Test fun reversedRevisionsAreRejected() {assertFails {RiskConsentHistoryCodec.encode(decision("2"),listOf(decision("2"),decision()))}}
    @Test fun latestSnapshotMustMatchAuditExactly() {assertFails {RiskConsentHistoryCodec.validate(change("consent",11,JsonPrimitive("101")))}}
    @Test fun systemActionCannotInventHumanActor() {assertFails {RiskConsentHistoryCodec.encode(decision("1","0","1","MODEL_CHANGED"),listOf(decision("1","0","1","MODEL_CHANGED")))}}
    @Test fun userActionRequiresActor() {assertFails {RiskConsentHistoryCodec.encode(decision(actor=null),listOf(decision(actor=null)))}}
    @Test fun systemActionCannotContainEnabledGrant() {assertFails {RiskConsentHistoryCodec.encode(decision(actor=null,action="VINEYARD_CHANGED"),listOf(decision(actor=null,action="VINEYARD_CHANGED")))}}
    @Test fun unknownActionIsRejected() {assertFails {RiskConsentHistoryCodec.validate(change("consent",12,JsonPrimitive("UNKNOWN")))}}
    @Test fun unknownModelIsRejected() {assertFails {RiskConsentHistoryCodec.validate(change("consent",4,JsonPrimitive("UNKNOWN")))}}
    @Test fun nullScopeIsRejected() {assertFails {RiskConsentHistoryCodec.validate(change("consent",1,JsonNull))}}
    @Test fun numericJsonCellCannotReplaceCanonicalString() {assertFails {RiskConsentHistoryCodec.validate(change("consent",0,JsonPrimitive(1)))}}
    @Test fun negativeAndNoncanonicalIdsAreRejected() {for(v in listOf("-1","0","01","+1"))assertFails {RiskConsentHistoryCodec.validate(change("consent",0,JsonPrimitive(v)))}}
    @Test fun invalidDateAndNegativeTimeAreRejected() {assertFails {RiskConsentHistoryCodec.validate(change("consent",7,JsonPrimitive("2026-02-30")))};assertFails {RiskConsentHistoryCodec.validate(change("consent",11,JsonPrimitive("-1")))}}
    @Test fun unknownFieldsDuplicateKeysAndWhitespaceAreRejected() {
        assertFails {RiskConsentHistoryCodec.validate(body().replaceFirst("{","{\"version\":2,"))}
        assertFails {RiskConsentHistoryCodec.validate(body()+" ")}
        assertFails {RiskConsentHistoryCodec.validate(body().dropLast(1)+",\"extra\":1}")}
    }
    @Test fun unsupportedVersionAndKindAreRejected() {assertFails {RiskConsentHistoryCodec.validate(body().replaceFirst("\"version\":2","\"version\":3"))};assertFails {RiskConsentHistoryCodec.validate(body().replace("CONSENT_HISTORY","JOURNAL"))}}
    @Test fun parserBoundsApplyBeforeGenericParsing() {assertFails {RiskConsentHistoryCodec.validate("[".repeat(9)+"]".repeat(9))};assertFails {RiskConsentHistoryCodec.validate("x".repeat(RiskConsentHistoryCodec.MAX_BYTES+1))}}
    @Test fun encodeBoundsApplyBeforeGenericSerialization() {
        val huge=decision().toMutableList().also {it[8]="x".repeat(RiskConsentHistoryCodec.MAX_BYTES+1)}
        assertFails {RiskConsentHistoryCodec.encode(huge,listOf(huge))}
        assertFails {RiskConsentHistoryCodec.encode(decision(),List(RiskConsentHistoryCodec.MAX_DECISIONS+1) {decision()})}
    }
    @Test fun strictUtf8RejectsUnpairedSurrogate() {val invalid=decision().toMutableList().also {it[8]="\uD800"};assertFails {RiskConsentHistoryCodec.encode(invalid,listOf(invalid))}}
    @Test fun legacyReaderStillRejectsConsentHistory() {assertFails {RiskAlertHistoryCodec.validate(body())}}
    @Test fun dispatcherRequiresExplicitConsentPermission() {
        assertFails {InertRiskHistoryCodec.validate(body(),setOf(InertRiskHistoryKind.JOURNAL))}
        assertFails {InertRiskHistoryCodec.validate(body(),emptySet())}
        val origin=InertRiskHistoryCodec.validate(body(),setOf(InertRiskHistoryKind.CONSENT))
        assertEquals(InertRiskHistoryKind.CONSENT,origin.kind);assertEquals(1L,origin.ownerId)
    }
    @Test fun legacyJournalStillValidatesAsItsOwnKind() {
        val assessment=assess(evidence());val e=checkNotNull(active().episode);val key=assessment.evidence.scope.canonicalKey
        val text=RiskAlertHistoryCodec.encode(listOf(key,"1","2","3","4","1",assessment.canonicalKey,RiskAlertJournalCodec.encodeState(active())),
            listOf(listOf(key,assessment.canonicalKey,assessment.evidence.canonicalKey,assessment.evidence.inputFingerprint,"0","86400000",RiskAlertJournalCodec.encodeAssessment(assessment),"input",null)),
            listOf(listOf(key,"1","1",e.status.name,RiskAlertJournalCodec.encodeEpisode(e))),listOf(listOf("1",key,"99","100","CREATED",assessment.canonicalKey,"1")))
        assertEquals(InertRiskHistoryKind.JOURNAL,InertRiskHistoryCodec.validate(text,setOf(InertRiskHistoryKind.JOURNAL)).kind)
        assertFails {InertRiskHistoryCodec.validate(text,setOf(InertRiskHistoryKind.CONSENT))}
    }
    @Test fun historyCannotBeginWithUnattributedSystemEvent() {val off=decision("1","0",null,"MODEL_CHANGED");assertFails {RiskConsentHistoryCodec.encode(off,listOf(off))}}
    @Test fun systemRevocationRequiresPriorGrantAndOriginalRecipe() {
        val off=decision("2","0",null,"MODEL_CHANGED");val repeated=decision("3","0",null,"MODEL_CHANGED")
        assertFails {RiskConsentHistoryCodec.encode(repeated,listOf(decision(),off,repeated))}
        val changed=off.toMutableList().also {it[8]="invented-model"}
        assertFails {RiskConsentHistoryCodec.encode(changed,listOf(decision(),changed))}
    }

}

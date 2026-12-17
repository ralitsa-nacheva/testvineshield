package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.PhenologicalStage
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import kotlin.test.*

class RiskCapturedInputCodecTest {
    private fun input():DiseaseRiskInput {
        val date=LocalDate(2026,12,17)
        return DiseaseRiskInput(Long.MAX_VALUE,2,3,"Europe/Sofia",listOf(DiseaseRiskWeatherPoint(
            Long.MAX_VALUE,-0.0,Double.fromBits(0x7ff8000000000001),null,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,0.3,
            EnvironmentalMeasurement(null,MeasurementSource.entries.first(),MeasurementConfidence.entries.first()),false)),
            listOf(DiseaseRiskDailyWeather(date,-0.0)),DiseaseRiskHostContext(PhenologicalStage.DORMANCY,
                DiseaseRiskOccurrenceEvidence(7,Long.MAX_VALUE,date,75),listOf(DiseaseRiskSymptomEvidence(9,null,"Лист 🌿","leaf",PhenologicalStage.DORMANCY,date,"moderate","before\u0000after\n\"quote\"\\")),date),date)
    }
    private fun body()=RiskCapturedInputCodec.encode(input())
    private fun replace(key:String,value:JsonElement):String {val map=Json.parseToJsonElement(body()).jsonObject.toMutableMap();map[key]=value;return JsonObject(map).toString()}
    @Test fun allFieldsRoundTripIncludingNullableWetnessMetadata() {val i=input();assertEquals(i,RiskCapturedInputCodec.decode(body()));assertEquals(body(),RiskCapturedInputCodec.encode(RiskCapturedInputCodec.decode(body())))}
    @Test fun floatingBitsPreserveSignedZeroAndNanPayload() {val p=RiskCapturedInputCodec.decode(body()).hourlyWeather.single();assertEquals((-0.0).toRawBits(),p.temperatureCelsius.toRawBits());assertEquals(0x7ff8000000000001,p.relativeHumidityPercent!!.toRawBits());assertEquals(Double.POSITIVE_INFINITY,p.precipitationMm);assertEquals(Double.NEGATIVE_INFINITY,p.soilMoisture0To1Cm)}
    @Test fun nullAndEmptyMetadataRemainDistinct() {val i=input().copy(hostContext=DiseaseRiskHostContext(null,null,emptyList()));assertEquals(i,RiskCapturedInputCodec.decode(RiskCapturedInputCodec.encode(i)))}
    @Test fun longIdentifiersNeverBecomeFloatingPointNumbers() {assertTrue(body().contains("\"9223372036854775807\""));assertEquals(Long.MAX_VALUE,RiskCapturedInputCodec.decode(body()).diseaseId)}
    @Test fun booleanMeasurementsKeepAllThreeValues() {for(v in listOf(true,false,null)) {val i=input();val p=i.hourlyWeather.single();val updated=i.copy(hourlyWeather=listOf(p.copy(leafWetness=p.leafWetness!!.copy(value=v))));assertEquals(v,RiskCapturedInputCodec.decode(RiskCapturedInputCodec.encode(updated)).hourlyWeather.single().leafWetness!!.value)}}
    @Test fun absentMeasurementDiffersFromPresentNullValue() {val i=input();val absent=i.copy(hourlyWeather=listOf(i.hourlyWeather.single().copy(leafWetness=null)));assertNotEquals(body(),RiskCapturedInputCodec.encode(absent));assertNull(RiskCapturedInputCodec.decode(RiskCapturedInputCodec.encode(absent)).hourlyWeather.single().leafWetness)}
    @Test fun everyMeasurementSourceAndConfidenceRoundTrips() {for(s in MeasurementSource.entries)for(c in MeasurementConfidence.entries) {val i=input();val value=i.copy(hourlyWeather=listOf(i.hourlyWeather.single().copy(leafWetness=EnvironmentalMeasurement(true,s,c))));assertEquals(value,RiskCapturedInputCodec.decode(RiskCapturedInputCodec.encode(value)))}}
    @Test fun everyStageRoundTrips() {for(stage in PhenologicalStage.entries) {val i=input().copy(hostContext=input().hostContext.copy(phenologicalStage=stage));assertEquals(stage,RiskCapturedInputCodec.decode(RiskCapturedInputCodec.encode(i)).hostContext.phenologicalStage)}}
    @Test fun decodingCreatesIndependentLists() {val first=RiskCapturedInputCodec.decode(body());val second=RiskCapturedInputCodec.decode(body());assertNotSame(first.hourlyWeather,second.hourlyWeather);assertNotSame(first.hostContext.observedSymptoms,second.hostContext.observedSymptoms)}
    @Test fun inputOrderIsPreservedRatherThanSorted() {val i=input();val points=listOf(i.hourlyWeather.single(),i.hourlyWeather.single().copy(timestamp=0));val value=i.copy(hourlyWeather=points);assertEquals(points,RiskCapturedInputCodec.decode(RiskCapturedInputCodec.encode(value)).hourlyWeather)}
    @Test fun nonpositiveScopeIsRejected() {assertFails {RiskCapturedInputCodec.encode(input().copy(vineyardId=0))}}
    @Test fun oversizedCellIsRejected() {assertFails {RiskCapturedInputCodec.encode(input().copy(timeZone="x".repeat(RiskCapturedInputCodec.MAX_CELL_BYTES+1)))}}
    @Test fun totalWireBudgetRejectsWithoutTruncation() {val i=input();assertFails {RiskCapturedInputCodec.encode(i.copy(hourlyWeather=List(20_000){i.hourlyWeather.single()}))}}
    @Test fun rowLimitIsCheckedBeforeReadingHugeList() {val huge=object:AbstractList<DiseaseRiskWeatherPoint>() {override val size=RiskCapturedInputCodec.MAX_ROWS+1;override fun get(index:Int):DiseaseRiskWeatherPoint=error("Must not read oversized list")};assertFailsWith<IllegalArgumentException>{RiskCapturedInputCodec.encode(input().copy(hourlyWeather=huge))}}
    @Test fun invalidUtf16IsRejected() {assertFails {RiskCapturedInputCodec.encode(input().copy(timeZone="\ud800"))}}
    @Test fun unknownVersionIsRejected() {assertFails {RiskCapturedInputCodec.decode(replace("version",JsonPrimitive(2)))}}
    @Test fun anotherKindIsRejected() {assertFails {RiskCapturedInputCodec.decode(replace("kind",JsonPrimitive("CONSENT_HISTORY")))}}
    @Test fun unknownRootFieldIsRejected() {assertFails {RiskCapturedInputCodec.decode(replace("extra",JsonNull))}}
    @Test fun whitespaceVariantIsRejected() {assertFails {RiskCapturedInputCodec.decode(" "+body())}}
    @Test fun duplicateRootKeyIsRejected() {assertFails {RiskCapturedInputCodec.decode(body().replace("\"version\":1,","\"version\":1,\"version\":1,"))}}
    @Test fun numericIdentifierInsteadOfStringIsRejected() {assertFails {RiskCapturedInputCodec.decode(replace("scope",JsonArray(listOf(JsonPrimitive(1),JsonPrimitive("2"),JsonPrimitive("3")))) )}}
    @Test fun leadingZeroIdentifierIsRejected() {assertFails {RiskCapturedInputCodec.decode(replace("scope",JsonArray(listOf(JsonPrimitive("01"),JsonPrimitive("2"),JsonPrimitive("3")))) )}}
    @Test fun wrongHourlyWidthIsRejected() {assertFails {RiskCapturedInputCodec.decode(replace("hourly",JsonArray(listOf(JsonArray(emptyList())))) )}}
    @Test fun invalidHexBitsAreRejected() {assertFails {RiskCapturedInputCodec.decode(body().replace("8000000000000000","not-bits"))}}
    @Test fun quotedBooleanIsRejected() {assertFails {RiskCapturedInputCodec.decode(body().replace(",false]",",\"false\"]"))}}
    @Test fun malformedDateIsRejected() {assertFails {RiskCapturedInputCodec.decode(replace("start",JsonPrimitive("2026-02-30")))}}
    @Test fun unknownStageIsRejected() {assertFails {RiskCapturedInputCodec.decode(body().replace("DORMANCY","UNKNOWN_STAGE"))}}
    @Test fun overDeepJsonIsRejectedBeforeParsing() {assertFails {RiskCapturedInputCodec.decode("[".repeat(10000)+"]".repeat(10000))}}
    @Test fun oversizeWireIsRejectedBeforeParsing() {assertFails {RiskCapturedInputCodec.decode("x".repeat(RiskCapturedInputCodec.MAX_BYTES+1))}}
    @Test fun truncatedStringIsRejected() {assertFails {RiskCapturedInputCodec.decode("{\"version\":\"unterminated")}}
}

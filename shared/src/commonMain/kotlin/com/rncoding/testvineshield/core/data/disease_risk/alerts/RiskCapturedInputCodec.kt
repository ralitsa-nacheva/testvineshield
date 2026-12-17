package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.PhenologicalStage
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

/** Exact model-input receipt body. Not authority, a model result, or a portable archive kind. */
internal object RiskCapturedInputCodec {
    const val MAX_BYTES=1_048_576
    const val MAX_CELL_BYTES=262_144
    const val MAX_ROWS=50_000
    private val bitsPattern=Regex("[0-9a-f]{16}")
    private class Writer {
        val out=StringBuilder();private var bytes=0
        fun raw(text:String) {val count=text.encodeToByteArray(throwOnInvalidSequence=true).size;require(count<=MAX_BYTES-bytes);bytes+=count;out.append(text)}
        fun text(value:String?) {
            if(value==null) raw("null") else {
                require(value.encodeToByteArray(throwOnInvalidSequence=true).size<=MAX_CELL_BYTES)
                raw(JsonPrimitive(value).toString())
            }
        }
        fun number(value:Long)=text(value.toString())
        fun real(value:Double?)=text(value?.toRawBits()?.toULong()?.toString(16)?.padStart(16,'0'))
        fun bool(value:Boolean?)=raw(value?.toString() ?: "null")
        fun <T> array(values:List<T>,write:(T)->Unit) {require(values.size<=MAX_ROWS);raw("[");values.forEachIndexed {i,v ->if(i>0)raw(",");write(v)};raw("]")}
    }
    fun encode(input:DiseaseRiskInput):String {
        require(listOf(input.diseaseId,input.vineyardId,input.blockId).all {it>0})
        require(input.hourlyWeather.size<=MAX_ROWS && input.dailyWeather.size<=MAX_ROWS && input.hostContext.observedSymptoms.size<=MAX_ROWS)
        val w=Writer()
        with(w) {
            raw("{\"version\":1,\"kind\":\"RISK_INPUT\",\"scope\":[");number(input.diseaseId);raw(",");number(input.vineyardId);raw(",");number(input.blockId)
            raw("],\"zone\":");text(input.timeZone);raw(",\"start\":");text(input.monitoringStartDate?.toString())
            raw(",\"host\":[");text(input.hostContext.phenologicalStage?.name);raw(",");text(input.hostContext.stageObservedOn?.toString());raw(",")
            val occurrence=input.hostContext.activeOccurrence
            if(occurrence==null) raw("null") else {
                raw("[");number(occurrence.occurrenceId);raw(",");number(occurrence.diseaseId);raw(",");text(occurrence.observedAt.toString());raw(",");number(occurrence.severityPercent.toLong());raw("]")
            }
            raw(",");array(input.hostContext.observedSymptoms) {s ->
                raw("[");number(s.symptomId);raw(",");text(s.code);raw(",");text(s.name);raw(",");text(s.plantPart);raw(",");text(s.phenologicalStage.name);raw(",");text(s.observedAt?.toString());raw(",");text(s.severity);raw(",");text(s.notes);raw("]")
            }
            raw("],\"hourly\":");array(input.hourlyWeather) {p ->
                raw("[");number(p.timestamp);raw(",");real(p.temperatureCelsius);raw(",");real(p.relativeHumidityPercent);raw(",");real(p.dewPointCelsius);raw(",");real(p.precipitationMm);raw(",");real(p.soilMoisture0To1Cm);raw(",");real(p.soilMoisture1To3Cm);raw(",")
                val wet=p.leafWetness
                if(wet==null) raw("null") else {raw("[");bool(wet.value);raw(",");text(wet.source.name);raw(",");text(wet.confidence.name);raw("]")}
                raw(",");bool(p.isDay);raw("]")
            }
            raw(",\"daily\":");array(input.dailyWeather) {d ->raw("[");text(d.date.toString());raw(",");real(d.meanLeafWetnessProbabilityPercent);raw("]")};raw("}")
        }
        return w.out.toString()
    }
    fun decode(body:String):DiseaseRiskInput {
        require(body.length<=MAX_BYTES && body.encodeToByteArray(throwOnInvalidSequence=true).size<=MAX_BYTES)
        // Bound nesting before generic JSON parsing, including malformed/adversarial inputs.
        var depth=0;var quoted=false;var escaped=false
        body.forEach {c ->
            if(quoted) {if(escaped)escaped=false else if(c=='\\')escaped=true else if(c=='"')quoted=false}
            else when(c) {'"'->quoted=true;'[','{'->{depth++;require(depth<=8)};']','}'->{depth--;require(depth>=0)}}
        }
        require(!quoted && depth==0)
        val root=Json.parseToJsonElement(body) as? JsonObject ?: error("Invalid captured input root")
        require(root.keys.toList()==listOf("version","kind","scope","zone","start","host","hourly","daily"))
        require(root["version"]==JsonPrimitive(1) && root["kind"]==JsonPrimitive("RISK_INPUT"))
        fun arr(e:JsonElement?,size:Int?=null):JsonArray {
            val a=e as? JsonArray ?: error("Invalid captured input array")
            require(a.size<=MAX_ROWS && (size==null || a.size==size));return a
        }
        fun text(e:JsonElement?):String {
            val p=e as? JsonPrimitive ?: error("Invalid captured input text");require(p.isString)
            return p.content.also {require(it.encodeToByteArray(throwOnInvalidSequence=true).size<=MAX_CELL_BYTES)}
        }
        fun optional(e:JsonElement?):String?=if(e==JsonNull)null else text(e)
        fun number(e:JsonElement?)=text(e).toLong()
        fun int(e:JsonElement?):Int=number(e).also {require(it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong())}.toInt()
        fun real(e:JsonElement?):Double?=optional(e)?.let {require(bitsPattern.matches(it));Double.fromBits(it.toULong(16).toLong())}
        fun bool(e:JsonElement?):Boolean? {
            if(e==JsonNull)return null
            val p=e as? JsonPrimitive ?: error("Invalid captured input Boolean");require(!p.isString);return requireNotNull(p.booleanOrNull)
        }
        fun date(e:JsonElement?):LocalDate?=optional(e)?.let(LocalDate::parse)
        val ids=arr(root["scope"],3);val host=arr(root["host"],4)
        val occurrence=if(host[2]==JsonNull)null else arr(host[2],4).let {DiseaseRiskOccurrenceEvidence(number(it[0]),number(it[1]),requireNotNull(date(it[2])),int(it[3]))}
        val symptoms=arr(host[3]).map {e ->val s=arr(e,8);DiseaseRiskSymptomEvidence(number(s[0]),optional(s[1]),text(s[2]),text(s[3]),PhenologicalStage.valueOf(text(s[4])),date(s[5]),optional(s[6]),optional(s[7]))}
        val hourly=arr(root["hourly"]).map {e ->val p=arr(e,9)
            val wet=if(p[7]==JsonNull)null else arr(p[7],3).let {EnvironmentalMeasurement(bool(it[0]),MeasurementSource.valueOf(text(it[1])),MeasurementConfidence.valueOf(text(it[2])))}
            DiseaseRiskWeatherPoint(number(p[0]),requireNotNull(real(p[1])),real(p[2]),real(p[3]),real(p[4]),real(p[5]),real(p[6]),wet,bool(p[8]))
        }
        val daily=arr(root["daily"]).map {e ->val d=arr(e,2);DiseaseRiskDailyWeather(requireNotNull(date(d[0])),real(d[1]))}
        val input=DiseaseRiskInput(number(ids[0]),number(ids[1]),number(ids[2]),text(root["zone"]),hourly,daily,
            DiseaseRiskHostContext(optional(host[0])?.let(PhenologicalStage::valueOf),occurrence,symptoms,date(host[1])),date(root["start"]))
        require(encode(input)==body) {"Noncanonical captured input"}
        return input
    }
}

package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.domain.disease_risk.alerts.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.AlertSeverity
import kotlinx.serialization.json.*

/** Versioned local-store codec. Not an imported-backup parser. Double bits avoid locale/rounding identity changes. */
internal object RiskAlertJournalCodec {
    private const val MAX_BYTES = 524288
    fun encodeState(state: RiskAlertSeriesState): String = bounded(buildJsonObject {
        put("version", 1); put("latest", assessment(state.latest)); put("count", state.episodeCount)
        put("episode", state.episode?.let(::episode) ?: JsonNull)
    })
    fun decodeState(text: String): RiskAlertSeriesState {
        val o = parse(text).obj("version", "latest", "count", "episode")
        require(o.num("version") == 1L)
        val latest = decodeAssessmentObject(o.getValue("latest"))
        val count = o.num("count"); require(count >= 0)
        val episode = o.getValue("episode").takeUnless { it == JsonNull }?.let(::decodeEpisodeObject)
        require((count == 0L) == (episode == null))
        if (episode != null) {
            require(episode.number == count && episode.firstEvidence.scope == latest.evidence.scope)
            require(episode.supportingEvidence.window.endExclusive <= latest.evidence.window.endExclusive)
        }
        val result = RiskAlertSeriesState(latest, count, episode)
        require(encodeState(result) == text) { "Noncanonical journal state" }
        return result
    }
    fun encodeAssessment(value: RiskAlertAssessment): String = bounded(assessment(value))
    fun decodeAssessment(text: String): RiskAlertAssessment {
        val result = decodeAssessmentObject(parse(text)); require(encodeAssessment(result) == text); return result
    }
    fun decodeEpisode(text: String): GeneratedRiskAlert {
        val result=decodeEpisodeObject(parse(text));require(encodeEpisode(result)==text);return result
    }
    fun encodeEpisode(value: GeneratedRiskAlert): String = bounded(episode(value))
    private fun assessment(value: RiskAlertAssessment) = buildJsonObject {
        put("evidence", evidence(value.evidence))
        when (value) {
            is RiskAlertAssessment.Positive -> { put("kind", "positive"); put("detail", value.severity.name) }
            is RiskAlertAssessment.Negative -> { put("kind", "negative"); put("detail", JsonNull) }
            is RiskAlertAssessment.Unavailable -> { put("kind", "unavailable"); put("detail", value.reason.name) }
        }
    }
    private fun decodeAssessmentObject(value: JsonElement): RiskAlertAssessment {
        val o = value.obj("evidence", "kind", "detail"); val e = decodeEvidence(o.getValue("evidence"))
        return when (o.str("kind")) {
            "positive" -> RiskAlertAssessment.Positive(e, AlertSeverity.valueOf(o.str("detail"))).also {
                require(it.severity == AlertSeverity.MEDIUM || it.severity == AlertSeverity.HIGH)
            }
            "negative" -> { require(o.getValue("detail") == JsonNull); RiskAlertAssessment.Negative(e) }
            "unavailable" -> RiskAlertAssessment.Unavailable(e, RiskAlertHoldReason.valueOf(o.str("detail")))
            else -> error("Unknown journal assessment")
        }
    }
    private fun evidence(value: RiskAlertEvidence) = buildJsonObject {
        val s = value.scope; val r = value.result
        put("scope", buildJsonArray {
            add(s.ownerId); add(s.vineyardId); add(s.blockId); add(s.diseaseId); add(s.modelType.name)
            add(s.modelVersion); add(s.configurationFingerprint); add(s.weatherGeneration)
        })
        put("start", value.window.startInclusive); put("end", value.window.endExclusive)
        put("input", value.inputFingerprint); put("origin", value.origin.name); put("at", r.calculatedAt)
        put("status", r.evaluationStatus.name); put("risk", r.riskLevel.name); put("confidence", r.confidence.name)
        put("event", r.event?.name?.let(::JsonPrimitive) ?: JsonNull); put("native", bits(r.nativeRiskValue))
        put("factors", buildJsonArray { r.factors.forEach { factor -> add(buildJsonObject {
            put("name", factor.name); put("value", bits(factor.value)); put("unit", factor.unit?.let(::JsonPrimitive) ?: JsonNull)
            put("satisfied", factor.satisfied?.let(::JsonPrimitive) ?: JsonNull)
        }) } })
    }
    private fun decodeEvidence(value: JsonElement): RiskAlertEvidence {
        val o = value.obj("scope", "start", "end", "input", "origin", "at", "status", "risk", "confidence", "event", "native", "factors")
        val a = o.getValue("scope").jsonArray; require(a.size == 8)
        val s = RiskAlertScope(a[0].number(), a[1].number(), a[2].number(), a[3].number(),
            DiseaseRiskModelType.valueOf(a[4].string()), a[5].string(), a[6].string(), a[7].string())
        val factors = o.getValue("factors").jsonArray; require(factors.size <= 64)
        val result = DiseaseRiskResult(s.diseaseId, s.vineyardId, s.blockId, o.num("at"), s.modelType, s.modelVersion,
            DiseaseRiskEvaluationStatus.valueOf(o.str("status")), DiseaseRiskLevel.valueOf(o.str("risk")),
            DiseaseRiskConfidence.valueOf(o.str("confidence")), o.getValue("event").takeUnless { it == JsonNull }
                ?.let { DiseaseRiskEvent.valueOf(it.string()) }, decodeBits(o.getValue("native")), factors.map {
                val f = it.obj("name", "value", "unit", "satisfied")
                DiseaseRiskFactor(f.str("name"), decodeBits(f.getValue("value")),
                    f.getValue("unit").takeUnless { v -> v == JsonNull }?.string(),
                    f.getValue("satisfied").takeUnless { v -> v == JsonNull }?.jsonPrimitive?.also { v -> require(!v.isString) }?.boolean)
            })
        return RiskAlertEvidence.capture(s, RiskAlertWindow(o.num("start"), o.num("end")), o.str("input"), result,
            RiskAlertEvidenceOrigin.valueOf(o.str("origin")))
    }
    private fun episode(value: GeneratedRiskAlert) = buildJsonObject {
        put("number", value.number); put("first", evidence(value.firstEvidence)); put("support", evidence(value.supportingEvidence))
        put("severity", value.severity.name); put("status", value.status.name); put("revision", value.revision)
        put("reviewed", value.reviewedAt?.let(::JsonPrimitive) ?: JsonNull)
        put("closed", value.closedBy?.let(::evidence) ?: JsonNull)
        put("reason", value.invalidationReason?.name?.let(::JsonPrimitive) ?: JsonNull)
    }
    private fun decodeEpisodeObject(value: JsonElement): GeneratedRiskAlert {
        val o = value.obj("number", "first", "support", "severity", "status", "revision", "reviewed", "closed", "reason")
        val first = decodeEvidence(o.getValue("first")); val support = decodeEvidence(o.getValue("support"))
        val status = GeneratedRiskAlertStatus.valueOf(o.str("status"))
        val closed = o.getValue("closed").takeUnless { it == JsonNull }?.let(::decodeEvidence)
        val reason = o.getValue("reason").takeUnless { it == JsonNull }?.let { RiskAlertInvalidationReason.valueOf(it.string()) }
        val reviewed = o.getValue("reviewed").takeUnless { it == JsonNull }?.number()
        require(o.num("number") > 0 && o.num("revision") > 0 && (reviewed == null || reviewed >= 0))
        require(first.scope == support.scope && (closed == null || closed.scope == first.scope))
        require(first.window.endExclusive <= support.window.endExclusive)
        require((status == GeneratedRiskAlertStatus.INVALIDATED) == (reason != null))
        if (status == GeneratedRiskAlertStatus.ACTIVE) require(closed == null)
        if (status == GeneratedRiskAlertStatus.RESOLVED) require(closed != null)
        val severity = AlertSeverity.valueOf(o.str("severity")); require(severity in setOf(AlertSeverity.MEDIUM, AlertSeverity.HIGH))
        return GeneratedRiskAlert(o.num("number"), first, support, severity, status, o.num("revision"), reviewed, closed, reason)
    }
    private fun bits(value: Double?): JsonElement = value?.let {
        require(it.isFinite()); JsonPrimitive((if (it == 0.0) 0L else it.toBits()).toString(16))
    } ?: JsonNull
    private fun decodeBits(value: JsonElement): Double? = value.takeUnless { it == JsonNull }?.string()?.toLong(16)?.let {
        Double.fromBits(it).also { number -> require(number.isFinite()) }
    }
    private fun bounded(value: JsonElement): String = value.toString().also { require(it.encodeToByteArray().size <= MAX_BYTES) }
    private fun parse(text: String): JsonElement {
        require(text.encodeToByteArray().size <= MAX_BYTES)
        var depth = 0; var quoted = false; var escaped = false
        text.forEach { c ->
            if (quoted) { if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false }
            else when (c) { '"' -> quoted = true; '{', '[' -> { depth++; require(depth <= 16) }; '}', ']' -> { depth--; require(depth >= 0) } }
        }
        require(!quoted && depth == 0)
        return Json.parseToJsonElement(text)
    }
    private fun JsonElement.obj(vararg keys: String): JsonObject = jsonObject.also { require(it.keys == keys.toSet()) }
    private fun JsonElement.string(): String = jsonPrimitive.also { require(it.isString) }.content
    private fun JsonElement.number(): Long = jsonPrimitive.also { require(!it.isString && it != JsonNull) }.long
    private fun JsonObject.str(name: String) = getValue(name).string()
    private fun JsonObject.num(name: String) = getValue(name).number()
}

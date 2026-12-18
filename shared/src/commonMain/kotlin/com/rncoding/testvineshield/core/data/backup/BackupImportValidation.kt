package com.rncoding.testvineshield.core.data.backup

import com.rncoding.testvineshield.core.domain.backup.*
import com.rncoding.testvineshield.core.domain.datamodels.*
import com.rncoding.testvineshield.core.domain.datamodels.enums.*
import com.rncoding.testvineshield.core.domain.datamodels.units.*
import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.data.disease_risk.DiseaseRiskStateCodec
import com.rncoding.testvineshield.core.data.local.database.seed.PredefinedDiseaseCatalogue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

internal typealias ImportRow = Map<String, BackupValue>
internal data class ValidatedBackupImport(val source: OwnedBackupSnapshot, val rows: Map<String, List<ImportRow>>, val legacy: Boolean) {
    val preview get() = BackupImportPreview(source.payloadVersion, source.capturedAtMillis,
        rows.getValue("vineyard").size, rows.values.sumOf { it.size },
        rows.getValue("disease").count { !it.builtIn() }, rows.getValue("symptom").count { !it.builtIn() }, legacy)
}
internal fun invalidImport(): Nothing = throw BackupPayloadException(BackupPayloadFailure.InvalidData)
internal fun importCheck(value: Boolean) { if (!value) invalidImport() }
internal fun ImportRow.text(column: String): String = (getValue(column) as BackupValue.Text).value
internal fun ImportRow.long(column: String): Long = (getValue(column) as BackupValue.Integer).value
internal fun ImportRow.builtIn() = getValue("is_predefined") == BackupValue.Integer(1)

/** Runs only after authenticated decryption and bounded JSON parsing. No archive SQL is accepted. */
internal object BackupImportValidation {
    private val archivedJson = Json { allowSpecialFloatingPointValues = true }
    fun validate(snapshot: OwnedBackupSnapshot, check: () -> Unit = {}): ValidatedBackupImport {
        BackupSnapshotValidation.validate(snapshot, check)
        val legacy = snapshot.payloadVersion == 1
        val rows = snapshot.tables.associate { table -> table.name to table.rows.map { values ->
            check()
            table.columns.zip(values).toMap().toMutableMap().also { row ->
                // The only missing fields in supported old schemas. No dates, quantities or units are invented.
                if (legacy && table.name == "disease") row["workspace_id"] = BackupValue.Null
                if (legacy && table.name == "symptom") {
                    row["workspace_id"] = BackupValue.Null
                    row["is_predefined"] = BackupValue.Integer(if (canonicalSymptom(row) != null) 1 else 0)
                }
                val fields = BackupImportFields.tables.getValue(table.name)
                importCheck(row.keys == fields.keys)
                for ((column, type) in fields) validateScalar(row.getValue(column), type, column)
                validateSemantics(table.name, row, snapshot.payloadVersion)
            }.toMap()
        } }.toMutableMap()
        if (legacy) rows["workspace"] = emptyList()
        if(snapshot.payloadVersion<4) rows["risk_alert_archive"]=emptyList()
        for (name in listOf("disease", "symptom")) {
            val entries = rows.getValue(name)
            val codes = HashSet<String>()
            for (row in entries) {
                check()
                if (row.builtIn()) {
                    importCheck(if (name == "disease") canonicalDisease(row) else canonicalSymptom(row) != null)
                }
                if (row["code"] != BackupValue.Null) importCheck(codes.add(row.text("code")))
                if (!row.builtIn()) {
                    val code = (row["code"] as? BackupValue.Text)?.value
                    importCheck(code == null || if (name == "disease")
                        PredefinedDiseaseCatalogue.diseases.none { it.code == code }
                        else ReferenceSymptom.entries.none { it.code == code })
                }
            }
        }
        validateRelations(rows, check)
        return ValidatedBackupImport(snapshot, rows.toMap(), legacy &&
            listOf("disease", "symptom").any { name -> rows.getValue(name).any { !it.builtIn() } })
    }

    private fun validateScalar(value: BackupValue, type: String, column: String) {
        if (value == BackupValue.Null) { importCheck(type.endsWith('?')); return }
        when (type.removeSuffix("?")) {
            "Long" -> { importCheck(value is BackupValue.Integer); if (column.endsWith("_id")) importCheck((value as BackupValue.Integer).value > 0) }
            "Int" -> importCheck(value is BackupValue.Integer && value.value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong())
            "Boolean" -> importCheck(value is BackupValue.Integer && value.value in 0..1)
            "Double" -> importCheck(value is BackupValue.Real && value.value.isFinite())
            else -> {
                importCheck(value is BackupValue.Text)
                val text = (value as BackupValue.Text).value
                when (type.removeSuffix("?")) {
                    "LocalDate" -> importCheck(LocalDate.parse(text).toString() == text)
                    "PhenologicalStage" -> PhenologicalStage.fromDbValue(text)
                    "ActivityPriority" -> ActivityPriority.fromDbValue(text)
                    "ActivityStatus" -> ActivityStatus.fromDbValue(text)
                    "DiseaseOccurrenceStatus" -> DiseaseOccurrenceStatus.fromDbValue(text)
                    "AlertStatus" -> AlertStatus.fromDbValue(text)
                    "AlertSeverity" -> AlertSeverity.fromDbValue(text)
                    "AreaUnit" -> AreaUnit.fromCode(text)
                    "LengthUnit" -> LengthUnit.fromCode(text)
                    "String" -> Unit
                    else -> invalidImport()
                }
            }
        }
    }

    private fun validateSemantics(table: String, row: ImportRow, payloadVersion:Int) {
        fun optional(column: String, validate: (BackupValue) -> Unit) { row[column]?.takeUnless { it == BackupValue.Null }?.let(validate) }
        fun nonnegative(vararg columns: String) { for (column in columns) optional(column) { value ->
            importCheck(when (value) { is BackupValue.Real -> value.value >= 0; is BackupValue.Integer -> value.value >= 0; else -> false })
        } }
        optional("time_zone") { TimeZone.of((it as BackupValue.Text).value) }
        optional("local_time") { val text=(it as BackupValue.Text).value; LocalTime.parse(text); importCheck(Regex("[0-2][0-9]:[0-5][0-9]").matches(text)) }
        optional("latitude") { importCheck((it as BackupValue.Real).value in -90.0..90.0) }
        optional("longitude") { importCheck((it as BackupValue.Real).value in -180.0..180.0) }
        if (table in setOf("vineyard", "block", "disease", "symptom")) importCheck(row.text("name").isNotBlank())
        when (table) {
            "risk_alert_archive" -> {
                val kinds=if(payloadVersion==4) setOf(com.rncoding.testvineshield.core.data.disease_risk.alerts.InertRiskHistoryKind.JOURNAL) else if(payloadVersion==5) setOf(com.rncoding.testvineshield.core.data.disease_risk.alerts.InertRiskHistoryKind.JOURNAL,com.rncoding.testvineshield.core.data.disease_risk.alerts.InertRiskHistoryKind.CONSENT) else if(payloadVersion==6) com.rncoding.testvineshield.core.data.disease_risk.alerts.InertRiskHistoryKind.entries.toSet()-com.rncoding.testvineshield.core.data.disease_risk.alerts.InertRiskHistoryKind.INPUT_FAILURE else com.rncoding.testvineshield.core.data.disease_risk.alerts.InertRiskHistoryKind.entries.toSet()
                val origin=com.rncoding.testvineshield.core.data.disease_risk.alerts.InertRiskHistoryCodec.validate(row.text("journal_payload"),kinds)
                importCheck(origin.ownerId==row.long("source_owner_id") && origin.key==row.text("source_stream_key"))
                importCheck(row.long("captured_at")>=0)
            }
            "vineyard" -> { nonnegative("size"); importCheck(row.text("updated_at") >= row.text("created_at")) }
            "block" -> { nonnegative("area", "row_count", "row_spacing")
                optional("area_unit") { AreaUnit.fromCode((it as BackupValue.Text).value) }
                optional("row_spacing_unit") { LengthUnit.fromCode((it as BackupValue.Text).value) }
                importCheck(row["stage_observed_on"] == BackupValue.Null || row["phenological_stage"] != BackupValue.Null)
            }
            "activity" -> {
                nonnegative("created_at", "updated_at", "treatment_product_quantity", "water_quantity", "treatment_product_rate")
                importCheck(row.long("updated_at") >= row.long("created_at"))
                importCheck(row.text("activity_type").isNotBlank() && row.text("season").isNotBlank())
                importCheck(row.text("status") != "completed" || row["completed_at"] != BackupValue.Null)
                // Legacy treatment_product_units is explicitly free text, not a standardized spray code.
            }
            "disease_occurrence" -> {
                importCheck(row.long("severity") in 0..100); nonnegative("created_at", "updated_at")
                importCheck(row.long("updated_at") >= row.long("created_at"))
                importCheck((row.text("status") == "resolved") == (row["cured_at"] != BackupValue.Null))
                optional("cured_at") { importCheck((it as BackupValue.Text).value >= row.text("observed_at")) }
            }
            "observed_symptom" -> { importCheck(row.long("severity") in 0..100); nonnegative("observed_at") }
            "harvest" -> { importCheck(row.text("units").isNotBlank() && row.text("season").isNotBlank()); nonnegative("quantity"); optional("brix_sugar_content") { importCheck((it as BackupValue.Real).value in 0.0..100.0) } }
            "spray_application" -> {
                nonnegative("revision", "treated_area", "water_quantity")
                importCheck(row.text("generation").isNotBlank())
                optional("area_unit") { AreaUnit.fromCode((it as BackupValue.Text).value) }
                optional("water_unit") { importCheck(SprayQuantityUnit.fromCode((it as BackupValue.Text).value).volume) }
                importCheck((row["treated_area"] == BackupValue.Null) == (row["area_unit"] == BackupValue.Null))
                importCheck((row["water_quantity"] == BackupValue.Null) == (row["water_unit"] == BackupValue.Null))
            }
            "spray_product" -> {
                nonnegative("line_position", "quantity", "rate_quantity", "rate_basis_quantity")
                importCheck(row.text("product_name").isNotBlank())
                for (column in listOf("quantity_unit", "rate_product_unit")) optional(column) { SprayQuantityUnit.fromCode((it as BackupValue.Text).value) }
                optional("rate_basis_unit") { SprayRateBasis.fromCode((it as BackupValue.Text).value) }
                importCheck((row["quantity"] == BackupValue.Null) == (row["quantity_unit"] == BackupValue.Null))
                val rate = listOf("rate_quantity", "rate_product_unit", "rate_basis_quantity", "rate_basis_unit").map { row[it] != BackupValue.Null }
                importCheck(rate.all { it } || rate.none { it }); optional("rate_basis_quantity") { importCheck((it as BackupValue.Real).value > 0) }
            }
            "disease_risk_evaluation" -> {
                DiseaseRiskModelType.valueOf(row.text("model_type")); DiseaseRiskEvaluationStatus.valueOf(row.text("evaluation_status"))
                DiseaseRiskLevel.valueOf(row.text("risk_level")); DiseaseRiskConfidence.valueOf(row.text("confidence"))
                optional("event") { DiseaseRiskEvent.valueOf((it as BackupValue.Text).value) }; nonnegative("calculated_at")
                importCheck(row.text("model_version").isNotBlank())
            }
            "disease_risk_model_state" -> {
                nonnegative("updated_at"); val type = DiseaseRiskModelType.valueOf(row.text("model_type"))
                boundedJson(row.text("state_payload"))
                importCheck(DiseaseRiskStateCodec().decode(type, row.text("state_type"), row.text("state_payload")) is DiseaseRiskStateCodec.DecodeResult.Success)
                importCheck(row.text("model_version").isNotBlank())
            }
            "disease_risk_monitoring_configuration" -> { DiseaseRiskModelType.valueOf(row.text("model_type")); val date=row.text("monitoring_start_date"); importCheck(LocalDate.parse(date).toString()==date) }
            "weather_cache_status" -> {
                importCheck(row.text("kind") in setOf("history", "forecast")); importCheck(row.text("state") in setOf("started", "succeeded", "failed"))
                nonnegative("attempted_at", "succeeded_at", "hours"); importCheck(row.text("generation").isNotBlank() && row.text("token").isNotBlank())
                if (row["coverage_start"] != BackupValue.Null && row["coverage_end"] != BackupValue.Null) importCheck(row.long("coverage_start") <= row.long("coverage_end"))
            }
            "weather_source", "weather_history_source" -> { importCheck(row.text("generation").isNotBlank()); nonnegative("fetched_at") }
            "weather_history_archive" -> {
                importCheck(row.long("row_version") == 1L); nonnegative("archived_at")
                boundedJson(row.text("row_json"), archived=true)
                val historical = archivedJson.decodeFromString<com.rncoding.testvineshield.core.data.local.database.entities.WeatherHistoryEntity>(row.text("row_json"))
                importCheck(historical.weatherId==row.long("weather_id") && historical.vineyardId==row.long("vineyard_id"))
            }
        }
    }

    internal fun canonicalDisease(row: ImportRow): Boolean = PredefinedDiseaseCatalogue.diseases.any { d ->
        row["code"] == BackupValue.Text(d.code ?: "") && row.text("name") == d.name && row.text("description") == d.description &&
            row.text("vectors") == d.vectors && row.text("factors") == d.factors && row.text("treatment_suggestion") == d.treatmentSuggestion
    }
    internal fun canonicalSymptom(row: ImportRow): ReferenceSymptom? = ReferenceSymptom.entries.singleOrNull { s ->
        row["code"] == BackupValue.Text(s.code) && row["name"] == BackupValue.Text(s.label) &&
            row["plant_part"] == BackupValue.Text(s.plantPart) && row["phenological_stage"] == BackupValue.Text(s.referenceStage.dbValue) && row["notes"] == BackupValue.Text("")
    }

    private fun validateRelations(rows: Map<String, List<ImportRow>>, check: () -> Unit) {
        val blocks=rows.getValue("block").associateBy { it.getValue("block_id") }
        for(row in rows.getValue("risk_alert_archive")) {
            check();importCheck(blocks.getValue(row.getValue("block_id"))["vineyard_id"]==row["vineyard_id"])
        }
        val diseases=rows.getValue("disease").associateBy { it.getValue("disease_id") }
        val symptoms=rows.getValue("symptom").associateBy { it.getValue("symptom_id") }
        for (link in rows.getValue("disease_symptom_cross_ref")) {
            check(); val disease=diseases.getValue(link.getValue("disease_id")); val symptom=symptoms.getValue(link.getValue("symptom_id"))
            if (disease.builtIn()) importCheck(symptom.builtIn() && canonicalSymptom(symptom)?.diseaseCode == disease.text("code"))
        }
        val occurrences=rows.getValue("disease_occurrence").associateBy { it.getValue("occurrence_id") }
        for (sighting in rows.getValue("occurrence_symptom_cross_ref")) {
            check(); val parent=occurrences.getValue(sighting.getValue("occurrence_id"))
            importCheck(sighting.text("observed_at") >= parent.text("observed_at"))
            if (parent["cured_at"] != BackupValue.Null) importCheck(sighting.text("observed_at") <= parent.text("cured_at"))
        }
        val activities=rows.getValue("activity").associateBy { it.getValue("activity_id") }
        for (link in rows.getValue("OccurrenceActivityCrossRef")) {
            check(); val occurrence=occurrences.getValue(link.getValue("occurrence_id")); val activity=activities.getValue(link.getValue("activity_id"))
            importCheck(activity.text("status") == "completed" && activity["completed_at"] == link["applied_at"])
            importCheck(occurrence["block_id"] == BackupValue.Null || occurrence["block_id"] == activity["block_id"])
        }
        for (table in listOf("disease_risk_evaluation", "disease_risk_model_state", "disease_risk_monitoring_configuration")) for(row in rows.getValue(table)) {
            check()
            val disease=diseases.getValue(row.getValue("disease_id"))
            val expected=when(DiseaseRiskModelType.valueOf(row.text("model_type"))) {
                DiseaseRiskModelType.POWDERY_MILDEW_ASCOSPORE, DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS -> DiseaseCatalogueCodes.GRAPE_POWDERY_MILDEW
                DiseaseRiskModelType.DOWNY_MILDEW_PRIMARY, DiseaseRiskModelType.DOWNY_MILDEW_SECONDARY -> DiseaseCatalogueCodes.GRAPE_DOWNY_MILDEW
                DiseaseRiskModelType.BOTRYTIS -> DiseaseCatalogueCodes.GRAPE_BOTRYTIS
            }
            importCheck(disease.builtIn() && disease["code"]==BackupValue.Text(expected))
        }
        for (table in listOf("weather_history", "weather_forecast")) {
            val slots=HashSet<Pair<BackupValue,BackupValue>>()
            for(row in rows.getValue(table)) importCheck(slots.add(row.getValue("vineyard_id") to row.getValue("timestamp")))
        }
        val positions=HashSet<Pair<BackupValue,BackupValue>>()
        for (line in rows.getValue("spray_product")) importCheck(positions.add(line.getValue("activity_id") to line.getValue("line_position")))
        // A missing trigger-maintained row would silently change the restored scientific provenance.
        val sources=rows.getValue("weather_source").associateBy { it.getValue("vineyard_id") }
        importCheck(sources.keys == rows.getValue("vineyard").map { it.getValue("vineyard_id") }.toSet())
        val stages=rows.getValue("block_stage_observation").associateBy { it.getValue("block_id") to it.getValue("observed_on") }
        for (block in rows.getValue("block")) if (block["stage_observed_on"] != BackupValue.Null) {
            importCheck(stages[block.getValue("block_id") to block.getValue("stage_observed_on")]?.get("stage") == block["phenological_stage"])
        }
    }

    internal fun remapArchive(row: ImportRow): BackupValue.Text {
        val json=Json { allowSpecialFloatingPointValues=true; encodeDefaults=true }
        val historical=json.decodeFromString<com.rncoding.testvineshield.core.data.local.database.entities.WeatherHistoryEntity>(row.text("row_json"))
        return BackupValue.Text(json.encodeToString(historical.copy(vineyardId=row.long("vineyard_id"))))
    }

    /** Bound recursion before the JSON parser; embedded payloads remain inert data. */
    private fun boundedJson(text: String, archived: Boolean = false) {
        val frames=mutableListOf<MutableSet<String>?>()
        var i=0
        while(i<text.length) when(val c=text[i]) {
            '{','[' -> { frames.add(if(c=='{') mutableSetOf() else null); importCheck(frames.size<=12); i++ }
            '}',']' -> { importCheck(frames.isNotEmpty()); frames.removeAt(frames.lastIndex); i++ }
            '"' -> {
                val start=i++; var escaped=false; var closed=false
                while(i<text.length) {
                    val ch=text[i++]
                    if(escaped) escaped=false else if(ch=='\\') escaped=true else if(ch=='"') { closed=true; break }
                }
                importCheck(closed)
                var next=i; while(next<text.length && text[next].isWhitespace()) next++
                if(next<text.length && text[next]==':') {
                    val keys=frames.lastOrNull() ?: invalidImport()
                    importCheck(keys.add(Json.decodeFromString<String>(text.substring(start,i))))
                }
            }
            else -> i++
        }
        importCheck(frames.isEmpty())
        importCheck((if (archived) archivedJson else Json).parseToJsonElement(text) is JsonObject)
    }
}

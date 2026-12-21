package com.rncoding.testvineshield.core.data.backup

/** Explicit schema-20 capture policy. Never derive SQL/table names from an imported archive. */
internal data class BackupReference(val column: String, val table: String, val targetColumn: String)
internal data class BackupTableSpec(
    val name: String, val columns: List<String>, val primaryKey: List<String>,
    val references: List<BackupReference>, val ownerBound: Boolean, val selectSql: String
)

internal object BackupTablePolicy {
    const val ROOM_VERSION = 20
    val excluded = setOf("risk_alert_attempt", "risk_input_failure", "risk_alert_consent", "risk_alert_consent_audit", "user", "security_settings", "risk_alert_stream", "risk_alert_receipt", "risk_alert_episode", "risk_alert_audit")
    val tables = listOf(
        BackupTableSpec(
            name = "risk_alert_archive",
            columns = listOf("archive_id", "vineyard_id", "block_id", "disease_id", "source_owner_id", "source_stream_key", "captured_at", "journal_payload"),
            primaryKey = listOf("archive_id"),
            references = listOf(BackupReference("vineyard_id", "vineyard", "vineyard_id"), BackupReference("block_id", "block", "block_id"), BackupReference("disease_id", "disease", "disease_id")),
            ownerBound = true,
            selectSql = """SELECT archive_id,vineyard_id,block_id,disease_id,source_owner_id,source_stream_key,captured_at,journal_payload FROM risk_alert_archive WHERE vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id=?1) ORDER BY archive_id """
        ),
        BackupTableSpec(
            name = "workspace",
            columns = listOf("workspace_id", "owner_user_id"),
            primaryKey = listOf("workspace_id"),
            references = listOf(),
            ownerBound = true,
            selectSql = """SELECT t."workspace_id", t."owner_user_id" FROM "workspace" AS t WHERE t.owner_user_id = ?1 ORDER BY t."workspace_id" """
        ),
        BackupTableSpec(
            name = "OccurrenceActivityCrossRef",
            columns = listOf("occurrence_id", "activity_id", "applied_at", "created_at", "notes"),
            primaryKey = listOf("occurrence_id", "activity_id"),
            references = listOf(BackupReference("occurrence_id", "disease_occurrence", "occurrence_id"), BackupReference("activity_id", "activity", "activity_id")),
            ownerBound = true,
            selectSql = """SELECT t."occurrence_id", t."activity_id", t."applied_at", t."created_at", t."notes" FROM "OccurrenceActivityCrossRef" AS t WHERE t.occurrence_id IN (SELECT occurrence_id FROM disease_occurrence WHERE vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1)) ORDER BY t."occurrence_id", t."activity_id" """
        ),
        BackupTableSpec(
            name = "activity",
            columns = listOf("activity_id", "vineyard_id", "block_id", "activity_type", "activity_description", "season", "phenological_stage", "priority", "status", "planned_at", "completed_at", "tool", "notes", "created_at", "updated_at", "treatment_product", "treatment_product_quantity", "treatment_product_units", "water_quantity", "treatment_product_rate"),
            primaryKey = listOf("activity_id"),
            references = listOf(BackupReference("vineyard_id", "vineyard", "vineyard_id"), BackupReference("block_id", "block", "block_id")),
            ownerBound = true,
            selectSql = """SELECT t."activity_id", t."vineyard_id", t."block_id", t."activity_type", t."activity_description", t."season", t."phenological_stage", t."priority", t."status", t."planned_at", t."completed_at", t."tool", t."notes", t."created_at", t."updated_at", t."treatment_product", t."treatment_product_quantity", t."treatment_product_units", t."water_quantity", t."treatment_product_rate" FROM "activity" AS t WHERE t.vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1) ORDER BY t."activity_id" """
        ),
        BackupTableSpec(
            name = "block",
            columns = listOf("block_id", "vineyard_id", "name", "area", "vine_variety", "color", "root_stock", "row_count", "row_spacing", "planted_at", "phenological_stage", "area_unit", "row_spacing_unit", "stage_observed_on"),
            primaryKey = listOf("block_id"),
            references = listOf(BackupReference("vineyard_id", "vineyard", "vineyard_id")),
            ownerBound = true,
            selectSql = """SELECT t."block_id", t."vineyard_id", t."name", t."area", t."vine_variety", t."color", t."root_stock", t."row_count", t."row_spacing", t."planted_at", t."phenological_stage", t."area_unit", t."row_spacing_unit", t."stage_observed_on" FROM "block" AS t WHERE t.vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1) ORDER BY t."block_id" """
        ),
        BackupTableSpec(
            name = "block_stage_observation",
            columns = listOf("block_id", "observed_on", "stage"),
            primaryKey = listOf("block_id", "observed_on"),
            references = listOf(BackupReference("block_id", "block", "block_id")),
            ownerBound = true,
            selectSql = """SELECT t."block_id", t."observed_on", t."stage" FROM "block_stage_observation" AS t WHERE t.block_id IN (SELECT block_id FROM block WHERE vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1)) ORDER BY t."block_id", t."observed_on" """
        ),
        BackupTableSpec(
            name = "disease",
            columns = listOf("disease_id", "code", "name", "description", "vectors", "factors", "treatment_suggestion", "is_predefined", "workspace_id"),
            primaryKey = listOf("disease_id"),
            references = listOf(BackupReference("workspace_id", "workspace", "workspace_id")),
            ownerBound = true,
            selectSql = """SELECT t."disease_id", t."code", t."name", t."description", t."vectors", t."factors", t."treatment_suggestion", t."is_predefined", t."workspace_id" FROM "disease" AS t WHERE t.is_predefined = 1 OR t.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id = ?1) ORDER BY t."disease_id" """
        ),
        BackupTableSpec(
            name = "disease_alert",
            columns = listOf("alert_id", "disease_id", "vineyard_id", "block_id", "created_at", "alert", "alert_status", "alert_severity", "phenological_stage"),
            primaryKey = listOf("alert_id"),
            references = listOf(BackupReference("disease_id", "disease", "disease_id"), BackupReference("vineyard_id", "vineyard", "vineyard_id"), BackupReference("block_id", "block", "block_id")),
            ownerBound = true,
            selectSql = """SELECT t."alert_id", t."disease_id", t."vineyard_id", t."block_id", t."created_at", t."alert", t."alert_status", t."alert_severity", t."phenological_stage" FROM "disease_alert" AS t WHERE t.vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1) ORDER BY t."alert_id" """
        ),
        BackupTableSpec(
            name = "disease_occurrence",
            columns = listOf("occurrence_id", "disease_id", "vineyard_id", "block_id", "observed_at", "severity", "status", "cured_at", "created_at", "updated_at", "notes"),
            primaryKey = listOf("occurrence_id"),
            references = listOf(BackupReference("disease_id", "disease", "disease_id"), BackupReference("vineyard_id", "vineyard", "vineyard_id"), BackupReference("block_id", "block", "block_id")),
            ownerBound = true,
            selectSql = """SELECT t."occurrence_id", t."disease_id", t."vineyard_id", t."block_id", t."observed_at", t."severity", t."status", t."cured_at", t."created_at", t."updated_at", t."notes" FROM "disease_occurrence" AS t WHERE t.vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1) ORDER BY t."occurrence_id" """
        ),
        BackupTableSpec(
            name = "disease_risk_evaluation",
            columns = listOf("evaluation_id", "disease_id", "vineyard_id", "block_id", "calculated_at", "model_type", "model_version", "evaluation_status", "risk_level", "confidence", "event", "native_risk_value"),
            primaryKey = listOf("evaluation_id"),
            references = listOf(BackupReference("disease_id", "disease", "disease_id"), BackupReference("vineyard_id", "vineyard", "vineyard_id"), BackupReference("block_id", "block", "block_id")),
            ownerBound = true,
            selectSql = """SELECT t."evaluation_id", t."disease_id", t."vineyard_id", t."block_id", t."calculated_at", t."model_type", t."model_version", t."evaluation_status", t."risk_level", t."confidence", t."event", t."native_risk_value" FROM "disease_risk_evaluation" AS t WHERE t.vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1) ORDER BY t."evaluation_id" """
        ),
        BackupTableSpec(
            name = "disease_risk_model_state",
            columns = listOf("vineyard_id", "block_id", "disease_id", "model_type", "model_version", "state_type", "state_payload", "updated_at"),
            primaryKey = listOf("vineyard_id", "block_id", "disease_id", "model_type"),
            references = listOf(BackupReference("disease_id", "disease", "disease_id"), BackupReference("vineyard_id", "vineyard", "vineyard_id"), BackupReference("block_id", "block", "block_id")),
            ownerBound = true,
            selectSql = """SELECT t."vineyard_id", t."block_id", t."disease_id", t."model_type", t."model_version", t."state_type", t."state_payload", t."updated_at" FROM "disease_risk_model_state" AS t WHERE t.vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1) ORDER BY t."vineyard_id", t."block_id", t."disease_id", t."model_type" """
        ),
        BackupTableSpec(
            name = "disease_risk_monitoring_configuration",
            columns = listOf("vineyard_id", "block_id", "disease_id", "model_type", "monitoring_start_date", "enabled"),
            primaryKey = listOf("vineyard_id", "block_id", "disease_id", "model_type"),
            references = listOf(BackupReference("vineyard_id", "vineyard", "vineyard_id"), BackupReference("block_id", "block", "block_id"), BackupReference("disease_id", "disease", "disease_id")),
            ownerBound = true,
            selectSql = """SELECT t."vineyard_id", t."block_id", t."disease_id", t."model_type", t."monitoring_start_date", t."enabled" FROM "disease_risk_monitoring_configuration" AS t WHERE t.vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1) ORDER BY t."vineyard_id", t."block_id", t."disease_id", t."model_type" """
        ),
        BackupTableSpec(
            name = "disease_symptom_cross_ref",
            columns = listOf("disease_id", "symptom_id"),
            primaryKey = listOf("disease_id", "symptom_id"),
            references = listOf(BackupReference("disease_id", "disease", "disease_id"), BackupReference("symptom_id", "symptom", "symptom_id")),
            ownerBound = true,
            selectSql = """SELECT t."disease_id", t."symptom_id" FROM "disease_symptom_cross_ref" AS t WHERE t.disease_id IN (SELECT disease_id FROM disease WHERE is_predefined = 1 OR workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id = ?1)) AND t.symptom_id IN (SELECT symptom_id FROM symptom WHERE is_predefined = 1 OR workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id = ?1)) ORDER BY t."disease_id", t."symptom_id" """
        ),
        BackupTableSpec(
            name = "harvest",
            columns = listOf("harvest_id", "block_id", "season", "harvest_date", "units", "quantity", "brix_sugar_content"),
            primaryKey = listOf("harvest_id"),
            references = listOf(BackupReference("block_id", "block", "block_id")),
            ownerBound = true,
            selectSql = """SELECT t."harvest_id", t."block_id", t."season", t."harvest_date", t."units", t."quantity", t."brix_sugar_content" FROM "harvest" AS t WHERE t.block_id IN (SELECT block_id FROM block WHERE vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1)) ORDER BY t."harvest_id" """
        ),
        BackupTableSpec(
            name = "observed_symptom",
            columns = listOf("observation_id", "symptom_id", "occurrence_id", "observed_at", "severity", "note"),
            primaryKey = listOf("observation_id"),
            references = listOf(BackupReference("occurrence_id", "disease_occurrence", "occurrence_id"), BackupReference("symptom_id", "symptom", "symptom_id")),
            ownerBound = true,
            selectSql = """SELECT t."observation_id", t."symptom_id", t."occurrence_id", t."observed_at", t."severity", t."note" FROM "observed_symptom" AS t WHERE t.occurrence_id IN (SELECT occurrence_id FROM disease_occurrence WHERE vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1)) ORDER BY t."observation_id" """
        ),
        BackupTableSpec(
            name = "occurrence_symptom_cross_ref",
            columns = listOf("occurrence_id", "symptom_id", "observed_at", "severity", "notes"),
            primaryKey = listOf("occurrence_id", "symptom_id", "observed_at"),
            references = listOf(BackupReference("occurrence_id", "disease_occurrence", "occurrence_id"), BackupReference("symptom_id", "symptom", "symptom_id")),
            ownerBound = true,
            selectSql = """SELECT t."occurrence_id", t."symptom_id", t."observed_at", t."severity", t."notes" FROM "occurrence_symptom_cross_ref" AS t WHERE t.occurrence_id IN (SELECT occurrence_id FROM disease_occurrence WHERE vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1)) ORDER BY t."occurrence_id", t."symptom_id", t."observed_at" """
        ),
        BackupTableSpec(
            name = "spray_application",
            columns = listOf("activity_id", "application_date", "local_time", "time_zone", "treated_area", "area_unit", "water_quantity", "water_unit", "notes", "revision", "generation"),
            primaryKey = listOf("activity_id"),
            references = listOf(BackupReference("activity_id", "activity", "activity_id")),
            ownerBound = true,
            selectSql = """SELECT t."activity_id", t."application_date", t."local_time", t."time_zone", t."treated_area", t."area_unit", t."water_quantity", t."water_unit", t."notes", t."revision", t."generation" FROM "spray_application" AS t WHERE t.activity_id IN (SELECT activity_id FROM activity WHERE vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1)) ORDER BY t."activity_id" """
        ),
        BackupTableSpec(
            name = "spray_product",
            columns = listOf("product_line_id", "activity_id", "line_position", "product_name", "quantity", "quantity_unit", "label_reference", "rate_quantity", "rate_product_unit", "rate_basis_quantity", "rate_basis_unit"),
            primaryKey = listOf("product_line_id"),
            references = listOf(BackupReference("activity_id", "spray_application", "activity_id")),
            ownerBound = true,
            selectSql = """SELECT t."product_line_id", t."activity_id", t."line_position", t."product_name", t."quantity", t."quantity_unit", t."label_reference", t."rate_quantity", t."rate_product_unit", t."rate_basis_quantity", t."rate_basis_unit" FROM "spray_product" AS t WHERE t.activity_id IN (SELECT activity_id FROM activity WHERE vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1)) ORDER BY t."product_line_id" """
        ),
        BackupTableSpec(
            name = "symptom",
            columns = listOf("symptom_id", "code", "name", "plant_part", "phenological_stage", "notes", "workspace_id", "is_predefined"),
            primaryKey = listOf("symptom_id"),
            references = listOf(BackupReference("workspace_id", "workspace", "workspace_id")),
            ownerBound = true,
            selectSql = """SELECT t."symptom_id", t."code", t."name", t."plant_part", t."phenological_stage", t."notes", t."workspace_id", t."is_predefined" FROM "symptom" AS t WHERE t.is_predefined = 1 OR t.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id = ?1) ORDER BY t."symptom_id" """
        ),
        BackupTableSpec(
            name = "vineyard",
            columns = listOf("vineyard_id", "user_id", "name", "size", "country", "city", "latitude", "longitude", "time_zone", "elevation", "sort_order", "created_at", "updated_at", "size_unit"),
            primaryKey = listOf("vineyard_id"),
            references = listOf(),
            ownerBound = true,
            selectSql = """SELECT t."vineyard_id", t."user_id", t."name", t."size", t."country", t."city", t."latitude", t."longitude", t."time_zone", t."elevation", t."sort_order", t."created_at", t."updated_at", t."size_unit" FROM "vineyard" AS t WHERE t.user_id = ?1 ORDER BY t."vineyard_id" """
        ),
        BackupTableSpec(
            name = "weather_cache_status",
            columns = listOf("vineyard_id", "kind", "generation", "token", "state", "attempted_at", "succeeded_at", "coverage_start", "coverage_end", "hours", "error", "latitude", "longitude", "time_zone"),
            primaryKey = listOf("vineyard_id", "kind"),
            references = listOf(BackupReference("vineyard_id", "vineyard", "vineyard_id")),
            ownerBound = true,
            selectSql = """SELECT t."vineyard_id", t."kind", t."generation", t."token", t."state", t."attempted_at", t."succeeded_at", t."coverage_start", t."coverage_end", t."hours", t."error", t."latitude", t."longitude", t."time_zone" FROM "weather_cache_status" AS t WHERE t.vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1) ORDER BY t."vineyard_id", t."kind" """
        ),
        BackupTableSpec(
            name = "weather_calculation",
            columns = listOf("weather_calc_id", "vineyard_id", "calculated_at", "count_wetness_hours_at_10C", "count_hours_at_21C", "powdery_mildew_initial_infection", "days_from_budburst", "primary_incubation_days_count_pd", "secondary_incubation_days_count_pd", "infection_score"),
            primaryKey = listOf("weather_calc_id"),
            references = listOf(BackupReference("vineyard_id", "vineyard", "vineyard_id")),
            ownerBound = true,
            selectSql = """SELECT t."weather_calc_id", t."vineyard_id", t."calculated_at", t."count_wetness_hours_at_10C", t."count_hours_at_21C", t."powdery_mildew_initial_infection", t."days_from_budburst", t."primary_incubation_days_count_pd", t."secondary_incubation_days_count_pd", t."infection_score" FROM "weather_calculation" AS t WHERE t.vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1) ORDER BY t."weather_calc_id" """
        ),
        BackupTableSpec(
            name = "weather_forecast",
            columns = listOf("forecast_id", "vineyard_id", "timestamp", "temperature_2m", "relative_humidity_2m", "dew_point_2m", "cloud_cover", "wind_speed_10m", "precipitation", "rain", "showers", "snowfall", "snow_depth", "weather_code", "freezing_level_height", "visibility", "soil_temperature_0cm", "soil_temperature_6cm", "soil_moisture_0_to_1cm", "soil_moisture_1_to_3cm", "is_day", "forecast_created_at"),
            primaryKey = listOf("forecast_id"),
            references = listOf(BackupReference("vineyard_id", "vineyard", "vineyard_id")),
            ownerBound = true,
            selectSql = """SELECT t."forecast_id", t."vineyard_id", t."timestamp", t."temperature_2m", t."relative_humidity_2m", t."dew_point_2m", t."cloud_cover", t."wind_speed_10m", t."precipitation", t."rain", t."showers", t."snowfall", t."snow_depth", t."weather_code", t."freezing_level_height", t."visibility", t."soil_temperature_0cm", t."soil_temperature_6cm", t."soil_moisture_0_to_1cm", t."soil_moisture_1_to_3cm", t."is_day", t."forecast_created_at" FROM "weather_forecast" AS t WHERE t.vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1) ORDER BY t."forecast_id" """
        ),
        BackupTableSpec(
            name = "weather_history",
            columns = listOf("weather_id", "vineyard_id", "timestamp", "temperature_2m", "relative_humidity_2m", "dew_point_2m", "cloud_cover", "wind_speed_10m", "precipitation", "rain", "showers", "snowfall", "snow_depth", "weather_code", "freezing_level_height", "visibility", "soil_temperature_0cm", "soil_temperature_6cm", "soil_moisture_0_to_1cm", "soil_moisture_1_to_3cm", "is_day"),
            primaryKey = listOf("weather_id"),
            references = listOf(BackupReference("vineyard_id", "vineyard", "vineyard_id")),
            ownerBound = true,
            selectSql = """SELECT t."weather_id", t."vineyard_id", t."timestamp", t."temperature_2m", t."relative_humidity_2m", t."dew_point_2m", t."cloud_cover", t."wind_speed_10m", t."precipitation", t."rain", t."showers", t."snowfall", t."snow_depth", t."weather_code", t."freezing_level_height", t."visibility", t."soil_temperature_0cm", t."soil_temperature_6cm", t."soil_moisture_0_to_1cm", t."soil_moisture_1_to_3cm", t."is_day" FROM "weather_history" AS t WHERE t.vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1) ORDER BY t."weather_id" """
        ),
        BackupTableSpec(
            name = "weather_history_archive",
            columns = listOf("archive_id", "vineyard_id", "weather_id", "archived_at", "generation", "latitude", "longitude", "time_zone", "row_json", "row_version"),
            primaryKey = listOf("archive_id"),
            references = listOf(BackupReference("vineyard_id", "vineyard", "vineyard_id")),
            ownerBound = true,
            selectSql = """SELECT t."archive_id", t."vineyard_id", t."weather_id", t."archived_at", t."generation", t."latitude", t."longitude", t."time_zone", t."row_json", t."row_version" FROM "weather_history_archive" AS t WHERE t.vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1) ORDER BY t."archive_id" """
        ),
        BackupTableSpec(
            name = "weather_history_source",
            columns = listOf("weather_id", "generation", "fetched_at", "latitude", "longitude", "time_zone"),
            primaryKey = listOf("weather_id"),
            references = listOf(BackupReference("weather_id", "weather_history", "weather_id")),
            ownerBound = true,
            selectSql = """SELECT t."weather_id", t."generation", t."fetched_at", t."latitude", t."longitude", t."time_zone" FROM "weather_history_source" AS t WHERE t.weather_id IN (SELECT weather_id FROM weather_history WHERE vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1)) ORDER BY t."weather_id" """
        ),
        BackupTableSpec(
            name = "weather_source",
            columns = listOf("vineyard_id", "generation"),
            primaryKey = listOf("vineyard_id"),
            references = listOf(BackupReference("vineyard_id", "vineyard", "vineyard_id")),
            ownerBound = true,
            selectSql = """SELECT t."vineyard_id", t."generation" FROM "weather_source" AS t WHERE t.vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id = ?1) ORDER BY t."vineyard_id" """
        ),
    )
}

package com.rncoding.testvineshield.core.data.backup

/** Trusted Room-15 scalar contract. Never populated from archive metadata or SQL. */
internal object BackupImportFields {
    val tables: Map<String, Map<String, String>> = mapOf(
        "block_stage_observation" to "block_id:Long observed_on:LocalDate stage:PhenologicalStage",
        "spray_application" to "activity_id:Long application_date:LocalDate local_time:String? time_zone:String treated_area:Double? area_unit:String? water_quantity:Double? water_unit:String? notes:String? revision:Long generation:String",
        "spray_product" to "product_line_id:Long activity_id:Long line_position:Int product_name:String quantity:Double? quantity_unit:String? label_reference:String? rate_quantity:Double? rate_product_unit:String? rate_basis_quantity:Double? rate_basis_unit:String?",
        "weather_calculation" to "weather_calc_id:Long vineyard_id:Long calculated_at:LocalDate count_wetness_hours_at_10C:Int count_hours_at_21C:Int powdery_mildew_initial_infection:Boolean days_from_budburst:Int primary_incubation_days_count_pd:Int secondary_incubation_days_count_pd:Int infection_score:Int",
        "weather_history" to "weather_id:Long vineyard_id:Long timestamp:Long temperature_2m:Double relative_humidity_2m:Double dew_point_2m:Double cloud_cover:Double wind_speed_10m:Double precipitation:Double rain:Double showers:Double snowfall:Double snow_depth:Double weather_code:Int freezing_level_height:Double visibility:Double soil_temperature_0cm:Double soil_temperature_6cm:Double soil_moisture_0_to_1cm:Double soil_moisture_1_to_3cm:Double is_day:Boolean",
        "disease_symptom_cross_ref" to "disease_id:Long symptom_id:Long",
        "symptom" to "symptom_id:Long code:String? name:String plant_part:String phenological_stage:PhenologicalStage notes:String workspace_id:Long? is_predefined:Boolean",
        "weather_source" to "vineyard_id:Long generation:String",
        "weather_history_source" to "weather_id:Long generation:String fetched_at:Long latitude:Double longitude:Double time_zone:String",
        "weather_cache_status" to "vineyard_id:Long kind:String generation:String token:String state:String attempted_at:Long succeeded_at:Long? coverage_start:Long? coverage_end:Long? hours:Int error:String? latitude:Double longitude:Double time_zone:String",
        "weather_history_archive" to "archive_id:Long vineyard_id:Long weather_id:Long archived_at:Long generation:String? latitude:Double? longitude:Double? time_zone:String? row_json:String row_version:Int",
        "activity" to "activity_id:Long vineyard_id:Long block_id:Long? activity_type:String activity_description:String season:String phenological_stage:PhenologicalStage? priority:ActivityPriority status:ActivityStatus planned_at:LocalDate completed_at:LocalDate? tool:String? notes:String? created_at:Long updated_at:Long treatment_product:String? treatment_product_quantity:Double? treatment_product_units:String? water_quantity:Double? treatment_product_rate:Double?",
        "disease_risk_model_state" to "vineyard_id:Long block_id:Long disease_id:Long model_type:String model_version:String state_type:String state_payload:String updated_at:Long",
        "occurrence_symptom_cross_ref" to "occurrence_id:Long symptom_id:Long observed_at:LocalDate severity:String notes:String",
        "vineyard" to "vineyard_id:Long user_id:Long name:String size:Double country:String city:String latitude:Double longitude:Double time_zone:String elevation:Double? sort_order:Int created_at:LocalDate updated_at:LocalDate size_unit:AreaUnit?",
        "disease" to "disease_id:Long code:String? name:String description:String vectors:String factors:String treatment_suggestion:String is_predefined:Boolean workspace_id:Long?",
        "disease_risk_evaluation" to "evaluation_id:Long disease_id:Long vineyard_id:Long block_id:Long calculated_at:Long model_type:String model_version:String evaluation_status:String risk_level:String confidence:String event:String? native_risk_value:Double?",
        "workspace" to "workspace_id:Long owner_user_id:Long?",
        "OccurrenceActivityCrossRef" to "occurrence_id:Long activity_id:Long applied_at:LocalDate created_at:LocalDate notes:String",
        "weather_forecast" to "forecast_id:Long vineyard_id:Long timestamp:Long temperature_2m:Double relative_humidity_2m:Double dew_point_2m:Double cloud_cover:Double wind_speed_10m:Double precipitation:Double rain:Double showers:Double snowfall:Double snow_depth:Double weather_code:Int freezing_level_height:Double visibility:Double soil_temperature_0cm:Double soil_temperature_6cm:Double soil_moisture_0_to_1cm:Double soil_moisture_1_to_3cm:Double is_day:Boolean forecast_created_at:Long",
        "disease_risk_monitoring_configuration" to "vineyard_id:Long block_id:Long disease_id:Long model_type:String monitoring_start_date:String enabled:Boolean",
        "harvest" to "harvest_id:Long block_id:Long season:String harvest_date:LocalDate units:String quantity:Double brix_sugar_content:Double?",
        "disease_alert" to "alert_id:Long disease_id:Long vineyard_id:Long block_id:Long? created_at:LocalDate alert:String alert_status:AlertStatus alert_severity:AlertSeverity phenological_stage:PhenologicalStage",
        "observed_symptom" to "observation_id:Long symptom_id:Long occurrence_id:Long observed_at:Long severity:Int note:String",
        "block" to "block_id:Long vineyard_id:Long name:String area:Double? vine_variety:String color:String root_stock:String row_count:Int? row_spacing:Double? planted_at:LocalDate? phenological_stage:PhenologicalStage? area_unit:AreaUnit? row_spacing_unit:LengthUnit? stage_observed_on:LocalDate?",
        "disease_occurrence" to "occurrence_id:Long disease_id:Long vineyard_id:Long block_id:Long? observed_at:LocalDate severity:Int status:DiseaseOccurrenceStatus cured_at:LocalDate? created_at:Long updated_at:Long notes:String?",
        "risk_alert_archive" to "archive_id:Long vineyard_id:Long block_id:Long disease_id:Long source_owner_id:Long source_stream_key:String captured_at:Long journal_payload:String",
    ).mapValues { (_, spec) -> spec.split(' ').associate { it.substringBefore(':') to it.substringAfter(':') } }
}

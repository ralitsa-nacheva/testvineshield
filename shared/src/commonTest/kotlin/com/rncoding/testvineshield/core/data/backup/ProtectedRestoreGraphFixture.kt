package com.rncoding.testvineshield.core.data.backup

import androidx.room.useWriterConnection
import com.rncoding.testvineshield.core.data.local.database.VineshieldDatabase
import com.rncoding.testvineshield.core.data.local.database.entities.WeatherHistoryEntity
import com.rncoding.testvineshield.core.data.local.database.seed.PredefinedDiseaseCatalogue
import com.rncoding.testvineshield.core.data.disease_risk.DiseaseRiskStateCodec
import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import com.rncoding.testvineshield.core.domain.disease_risk.powdery.PowderyMildewRiskState
import com.rncoding.testvineshield.core.domain.datamodels.ReferenceSymptom
import com.rncoding.testvineshield.core.domain.backup.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

import com.rncoding.testvineshield.core.domain.disease_risk.alerts.*
import com.rncoding.testvineshield.core.domain.disease_risk.*
import com.rncoding.testvineshield.core.data.disease_risk.alerts.*

// Deliberate self-contained copy of the accepted all-table fixture: existing tests stay unchanged.
internal suspend fun seedProtectedRestoreGraph(db: VineshieldDatabase, source: Long) {
        db.diseaseDao().insertPredefinedDiseases(listOf(PredefinedDiseaseCatalogue.diseases.first().copy(diseaseId=100)))
        val ref=ReferenceSymptom.POWDERY_LEAF_PATCH
        val model=DiseaseRiskStateCodec().encode(DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS,PowderyMildewRiskState())
        val archived=WeatherHistoryEntity(weatherId=100L,vineyardId=100L,timestamp=1L,hourlyTemp2m=1.0,relativeHumidity2m=1.0,dewPoint2m=1.0,cloudCover=1.0,windSpeed10m=1.0,precipitation=1.0,rain=1.0,showers=1.0,snowfall=1.0,snowDepth=1.0,weatherCode=1,freezingLevelHeight=1.0,visibility=1.0,soilTemperature0cm=1.0,soilTemperature6cm=1.0,soilMoisture0to1cm=1.0,soilMoisture1to3cm=1.0,isDay=true)
        fun history(owner:Long):List<List<List<String?>>> {
            val scope=RiskAlertScope(owner,100,100,100,DiseaseRiskModelType.POWDERY_MILDEW_UC_DAVIS,
                "UC_DAVIS_GUBLER_THOMAS_HOURLY_REVISED_V2","a".repeat(64),"original-generation")
            val a=assess(evidence(scope=scope,event=DiseaseRiskEvent.CONIDIAL_RISK_UPDATED))
            val state=RiskAlertLifecycle.apply(null,a,null).state;val e=checkNotNull(state.episode)
            return listOf(listOf(listOf(scope.canonicalKey,owner.toString(),"100","100","100","1",a.canonicalKey,RiskAlertJournalCodec.encodeState(state))),
                listOf(listOf(scope.canonicalKey,a.canonicalKey,a.evidence.canonicalKey,a.evidence.inputFingerprint,"0","86400000",RiskAlertJournalCodec.encodeAssessment(a),"captured-input",null)),
                listOf(listOf(scope.canonicalKey,"1","1",e.status.name,RiskAlertJournalCodec.encodeEpisode(e))),
                listOf(listOf("1",scope.canonicalKey,owner.toString(),"123","CREATED",a.canonicalKey,"1")))
        }
        val archivedJournal=history(887)
        val archivedBody=RiskAlertHistoryCodec.encode(archivedJournal[0].single(),archivedJournal[1],archivedJournal[2],archivedJournal[3])
        db.useWriterConnection { c ->
            val complete=mutableSetOf("workspace","disease")
            val remaining=BackupTablePolicy.tables.filter { it.name !in complete }.toMutableList()
            while(remaining.isNotEmpty()) {
                val spec=remaining.first { it.references.all { r -> r.table in complete } }
                val row=BackupImportFields.tables.getValue(spec.name).mapValues { (column,type) ->
                    if(type.endsWith('?')) BackupValue.Null else when(type) {
                        "Long","Int" -> BackupValue.Integer(if(column.endsWith("_id")) 100 else 1)
                        "Double" -> BackupValue.Real(1.0)
                        "Boolean" -> BackupValue.Integer(1)
                        "LocalDate" -> BackupValue.Text("2026-12-01")
                        "PhenologicalStage" -> BackupValue.Text("dormancy")
                        "ActivityPriority" -> BackupValue.Text("medium")
                        "ActivityStatus" -> BackupValue.Text("completed")
                        "DiseaseOccurrenceStatus" -> BackupValue.Text("active")
                        "AlertStatus" -> BackupValue.Text("active")
                        "AlertSeverity" -> BackupValue.Text("low")
                        else -> BackupValue.Text("fixture")
                    }
                }.toMutableMap()
                if(spec.name=="risk_alert_archive") {
                    row["source_owner_id"]=BackupValue.Integer(887)
                    row["source_stream_key"]=BackupValue.Text(checkNotNull(archivedJournal[0].single()[0]))
                    row["journal_payload"]=BackupValue.Text(archivedBody)
                }
                if(spec.name=="vineyard") row["user_id"]=BackupValue.Integer(source)
                if("time_zone" in row) row["time_zone"]=BackupValue.Text("Europe/Sofia")
                if("generation" in row) row["generation"]=BackupValue.Text("original-generation")
                if(spec.name=="block") {row["phenological_stage"]=BackupValue.Text("dormancy");row["stage_observed_on"]=BackupValue.Text("2026-12-01")}
                if(spec.name=="activity") row["completed_at"]=BackupValue.Text("2026-12-01")
                if("model_type" in row) row["model_type"]=BackupValue.Text("POWDERY_MILDEW_UC_DAVIS")
                if(spec.name=="disease_risk_evaluation") {
                    row["evaluation_status"]=BackupValue.Text("CALCULATED");row["risk_level"]=BackupValue.Text("LOW");row["confidence"]=BackupValue.Text("LOW")
                }
                if(spec.name=="disease_risk_model_state") { row["state_type"]=BackupValue.Text(model.stateType);row["state_payload"]=BackupValue.Text(model.statePayload) }
                if(spec.name=="disease_risk_monitoring_configuration") row["monitoring_start_date"]=BackupValue.Text("2026-12-01")
                if(spec.name=="weather_cache_status") {row["kind"]=BackupValue.Text("history");row["state"]=BackupValue.Text("succeeded")}
                if(spec.name=="weather_history_archive") row["row_json"]=BackupValue.Text(Json.encodeToString(archived))
                if(spec.name=="symptom") {
                    row["code"]=BackupValue.Text(ref.code);row["name"]=BackupValue.Text(ref.label);row["plant_part"]=BackupValue.Text(ref.plantPart)
                    row["phenological_stage"]=BackupValue.Text(ref.referenceStage.dbValue);row["notes"]=BackupValue.Text("")
                }
                if(spec.name=="weather_source") c.usePrepared("UPDATE weather_source SET generation='original-generation' WHERE vineyard_id=100") {it.step()}
                else if(spec.name!="block_stage_observation") c.usePrepared("INSERT INTO \"${spec.name}\" (${spec.columns.joinToString(",") { "\"$it\"" }}) VALUES (${spec.columns.indices.joinToString(",") { "?${it+1}" }})") { st ->
                    spec.columns.forEachIndexed { index,col -> when(val v=row.getValue(col)) {
                        BackupValue.Null -> st.bindNull(index+1)
                        is BackupValue.Integer -> st.bindLong(index+1,v.value)
                        is BackupValue.Real -> st.bindDouble(index+1,v.value)
                        is BackupValue.Text -> st.bindText(index+1,v.value)
                    } };st.step()
                }
                complete.add(spec.name);remaining.remove(spec)
            }
            c.usePrepared("INSERT INTO disease(disease_id,code,name,description,vectors,factors,treatment_suggestion,is_predefined,workspace_id) SELECT 101,'private-code','Custom','','','','',0,workspace_id FROM workspace WHERE owner_user_id=?1") {it.bindLong(1,source);it.step()}
            val live=history(source)
            for((index,table) in listOf("risk_alert_stream","risk_alert_receipt","risk_alert_episode","risk_alert_audit").withIndex()) {
                val values=live[index].single()
                c.usePrepared("INSERT INTO $table VALUES (${values.indices.joinToString(",") { "?${it+1}" }})") { st ->
                    values.forEachIndexed { i,v -> if(v==null) st.bindNull(i+1) else st.bindText(i+1,v) };check(!st.step())
                }
            }
        }
    }

package com.rncoding.testvineshield.core.data.disease_risk.alerts

import com.rncoding.testvineshield.core.domain.disease_risk.DiseaseRiskModelType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Complete typed equality stamp, not a cryptographic digest or authorization token. No source SQL. */
internal class RiskInputSourceStamp(private val sql:RiskAlertJournalSql) {
    private val out=StringBuilder("risk-input-source-v2;")
    private var bytes=0L
    private var rows=0
    private fun append(value:String) { bytes+=value.encodeToByteArray(throwOnInvalidSequence=true).size;check(bytes<=4L*1024*1024) { "Risk source capture is too large." };out.append(value) }
    private suspend fun read(label:String,from:String,columns:List<String>,where:String,order:String,values:Array<out Any?>) {
        val context=currentCoroutineContext();context.ensureActive();append(label+";")
        val query="SELECT "+(columns+columns.map { "length(CAST($it AS BLOB))" }+columns.map { "CASE WHEN typeof($it)='text' THEN CAST($it AS BLOB) ELSE NULL END" }).joinToString(",")+
            " FROM $from WHERE $where ORDER BY $order LIMIT 50001"
        sql.statement(query) { s ->
            s.bindJournal(values);var count=0
            while(s.step()) {
                context.ensureActive();check(++rows<=50000) { "Risk source row limit exceeded." };count++;append("[")
                for(i in columns.indices) {
                    if(!s.isNull(i)) check(s.getLong(columns.size+i)<=1_048_576) { "Risk source cell is too large." }
                    append(when(s.getColumnType(i)) {
                        1 -> "I${s.getLong(i)};"
                        2 -> { val value=s.getDouble(i);check(value.isFinite());"R${(if(value==0.0) 0.0 else value).toBits().toString(16)};" }
                        3 -> { val raw=s.getBlob(columns.size*2+i);val text=try { raw.decodeToString(throwOnInvalidSequence=true) } catch(_:Exception) { error("Risk source text is invalid.") };"T${raw.size}:$text;" }
                        5 -> "N;"
                        else -> error("Unsupported risk source value.")
                    })
                }
                append("]")
            }
            append("count=$count;")
        }
    }
    suspend fun capture(vineyard:Long,block:Long,disease:Long,type:DiseaseRiskModelType,start:Long?,end:Long?):String {
        require(listOf(vineyard,block,disease).all { it>0 })
        val args=arrayOf<Any?>(vineyard,block,disease)
        val owner=sql.statement("""SELECT v.user_id FROM vineyard v JOIN block b ON b.vineyard_id=v.vineyard_id
            JOIN disease d ON d.disease_id=?3 WHERE v.vineyard_id=?1 AND b.block_id=?2
            AND (d.is_predefined=1 OR d.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id=v.user_id))""") {
            it.bindJournal(args);check(it.step()) { "Risk scope is unavailable." };it.getLong(0).also { n -> check(n>0 && !it.step()) }
        }
        read("scope","vineyard v JOIN block b ON b.vineyard_id=v.vineyard_id JOIN disease d ON d.disease_id=?3 LEFT JOIN weather_source g ON g.vineyard_id=v.vineyard_id",
            listOf("v.user_id","v.latitude","v.longitude","v.time_zone","v.elevation","b.vineyard_id","b.phenological_stage","b.stage_observed_on","d.code","d.is_predefined","d.workspace_id","g.generation"),
            "v.vineyard_id=?1 AND b.block_id=?2","v.vineyard_id",args)
        val scoped=arrayOf<Any?>(vineyard,block,disease,type.name)
        read("configuration","disease_risk_monitoring_configuration",listOf("monitoring_start_date","enabled"),
            "vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND model_type=?4","model_type",scoped)
        val consentArgs=arrayOf<Any?>(vineyard,block,disease,type.name,owner)
        val consentWhere="vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND model_type=?4 AND owner_id=?5"
        val consentColumns=listOf("owner_id","vineyard_id","block_id","disease_id","model_type","revision","enabled",
            "monitoring_start_date","model_version","policy_version","updated_by","updated_at","last_action")
        val auditColumns=consentColumns.map {when(it) {"updated_by"->"actor_id";"updated_at"->"acted_at";"last_action"->"action";else->it}}
        // Missing decision is a distinct, valid OFF source state. Never synthesize a grant here.
        read("consent","risk_alert_consent",consentColumns,consentWhere,"revision",consentArgs)
        read("consent-audit-head","risk_alert_consent_audit",auditColumns,
            "$consentWhere AND revision=(SELECT revision FROM risk_alert_consent WHERE $consentWhere)","revision",consentArgs)
        // Check a coherent current decision/audit pair AFTER the bounded typed reads above.
        val same=consentColumns.zip(auditColumns).joinToString(" AND ") {(decision,audit)->"c.$decision COLLATE BINARY IS a.$audit"}
        sql.statement("""SELECT 1 FROM risk_alert_consent c WHERE c.vineyard_id=?1 AND c.block_id=?2 AND c.disease_id=?3
            AND c.model_type=?4 AND c.owner_id=?5 AND NOT EXISTS
            (SELECT 1 FROM risk_alert_consent_audit a WHERE $same) LIMIT 1""") {
            it.bindJournal(consentArgs);check(!it.step()) { "Risk consent audit head is inconsistent." }
        }
        read("state","disease_risk_model_state",listOf("model_version","state_type","state_payload","updated_at"),
            "vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND model_type=?4","model_type",scoped)
        read("stage","block_stage_observation",listOf("observed_on","stage"),"block_id=?1","observed_on",arrayOf(block))
        read("occurrence","disease_occurrence",listOf("occurrence_id","disease_id","observed_at","severity","status"),
            "vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND status='active'","observed_at,occurrence_id",args)
        val active="SELECT occurrence_id FROM disease_occurrence WHERE vineyard_id=?1 AND block_id=?2 AND disease_id=?3 AND status='active' ORDER BY observed_at DESC,occurrence_id DESC LIMIT 1"
        // Mirror the actual host provider's selected latest occurrence, including child catalogue scope.
        sql.statement("""SELECT 1 FROM occurrence_symptom_cross_ref os JOIN symptom s ON s.symptom_id=os.symptom_id
            WHERE os.occurrence_id IN ($active) AND COALESCE((s.is_predefined=1 AND s.workspace_id IS NULL) OR
            (s.is_predefined=0 AND s.workspace_id IN (SELECT workspace_id FROM workspace WHERE owner_user_id=?4)),0)=0 LIMIT 1""") {
            it.bindJournal(arrayOf<Any?>(vineyard,block,disease,owner));check(!it.step()) { "Risk symptom scope is unavailable." }
        }
        read("symptoms","occurrence_symptom_cross_ref os JOIN symptom s ON s.symptom_id=os.symptom_id",
            listOf("s.symptom_id","s.code","s.name","s.plant_part","s.phenological_stage","os.observed_at","os.severity","os.notes","s.is_predefined","s.workspace_id"),
            "os.occurrence_id IN ($active)","os.observed_at,s.symptom_id",args)
        if(start!=null && end!=null) {
            require(start>=0 && end>start)
            append("window=$start,$end;")
            read("weather","weather_history w JOIN weather_history_source p ON p.weather_id=w.weather_id JOIN weather_source g ON g.vineyard_id=w.vineyard_id AND g.generation=p.generation",
                listOf("w.weather_id","w.timestamp","w.temperature_2m","w.relative_humidity_2m","w.dew_point_2m","w.precipitation","w.soil_moisture_0_to_1cm","w.soil_moisture_1_to_3cm","w.is_day","p.generation","p.fetched_at","p.latitude","p.longitude","p.time_zone"),
                "w.vineyard_id=?1 AND w.timestamp>=?2 AND w.timestamp<?3","w.timestamp,w.weather_id",arrayOf<Any?>(vineyard,start,end))
        }
        currentCoroutineContext().ensureActive();return out.toString()
    }
}

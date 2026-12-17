package com.rncoding.testvineshield.core.data.disease_risk.alerts

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class InertConsentHistoryCapsule(val origin:RiskConsentHistoryOrigin,val body:String)

/** Caller supplies the same confined reader transaction as its portable graph. Used by the portable backup reader; never recreates live consent. */
internal suspend fun captureRiskConsentHistory(sql:RiskAlertJournalSql,ownerId:Long,maxCapsules:Int,maxTotalBytes:Long):List<InertConsentHistoryCapsule> {
    require(ownerId>0 && maxCapsules in 0..100_000 && maxTotalBytes>=0)
    val context=currentCoroutineContext();context.ensureActive()
    var materialized=0L;var encoded=0L
    val numericColumns=setOf(0,1,2,3,5,6,10,11)
    val names=listOf("owner_id","vineyard_id","block_id","disease_id","model_type","revision","enabled","monitoring_start_date","model_version","policy_version","updated_by","updated_at","last_action")
    fun projection(columns:List<String>)=(columns+columns.map {"length(CAST($it AS BLOB))"}+columns.map {"CAST($it AS BLOB)"}).joinToString(",")
    suspend fun read(query:String,values:Array<out Any?>,limit:Int,maxReadBytes:Long):List<List<String?>> = sql.statement(query) {s ->
        s.bindJournal(values);var readBytes=0L;buildList {
            while(s.step()) {
                context.ensureActive();check(size<limit) {"Consent history row limit exceeded."}
                add(List(13) {i ->
                    if(s.isNull(i)) {check(i==10);null} else {
                        val numeric=i in numericColumns
                        check(s.getColumnType(i)==if(numeric) 1 else 3)
                        val bytes=s.getLong(13+i);check(bytes in 0..128)
                        readBytes+=bytes;check(readBytes<=maxReadBytes) {"Consent history read limit exceeded."}
                        materialized+=bytes;check(materialized<=maxTotalBytes) {"Consent history byte limit exceeded."}
                        s.getBlob(26+i).decodeToString(throwOnInvalidSequence=true)
                    }
                })
            }
        }
    }
    val rows=read("""SELECT ${projection(names.map {"c.$it"})} FROM risk_alert_consent c
        JOIN vineyard v ON v.vineyard_id=c.vineyard_id
        JOIN block b ON b.block_id=c.block_id AND b.vineyard_id=v.vineyard_id
        JOIN disease d ON d.disease_id=c.disease_id
        WHERE c.owner_id=?1 AND v.user_id=?1 AND (d.is_predefined=1 OR d.workspace_id IN
            (SELECT workspace_id FROM workspace WHERE owner_user_id=?1))
        ORDER BY c.vineyard_id,c.block_id,c.disease_id,c.model_type COLLATE BINARY LIMIT ?2""",arrayOf(ownerId,maxCapsules.toLong()+1),maxCapsules,maxTotalBytes)
    val auditNames=names.map {when(it) {"updated_by" -> "actor_id";"updated_at" -> "acted_at";"last_action" -> "action";else -> it}}
    return rows.map {row ->
        context.ensureActive()
        val args=arrayOf<Any?>(ownerId,requireNotNull(row[1]).toLong(),requireNotNull(row[2]).toLong(),requireNotNull(row[3]).toLong(),row[4])
        val audit=read("""SELECT ${projection(auditNames)} FROM risk_alert_consent_audit WHERE
            owner_id=?1 AND vineyard_id=?2 AND block_id=?3 AND disease_id=?4 AND model_type=?5
            ORDER BY revision LIMIT 100001""",args,RiskConsentHistoryCodec.MAX_DECISIONS,RiskConsentHistoryCodec.MAX_BYTES.toLong())
        val body=RiskConsentHistoryCodec.encode(row,audit)
        encoded+=body.encodeToByteArray(throwOnInvalidSequence=true).size
        check(encoded<=maxTotalBytes) {"Encoded consent history exceeds byte limit."}
        InertConsentHistoryCapsule(RiskConsentHistoryCodec.validate(body),body)
    }
}

package com.rncoding.testvineshield.core.data.backup

import com.rncoding.testvineshield.core.data.disease_risk.alerts.captureRiskAttemptHistory
import com.rncoding.testvineshield.core.data.disease_risk.alerts.captureRiskInputFailureHistory
import androidx.room.PooledConnection
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertJournalSql
import com.rncoding.testvineshield.core.data.disease_risk.alerts.captureRiskConsentHistory
import com.rncoding.testvineshield.core.data.disease_risk.alerts.RiskAlertHistoryCodec
import com.rncoding.testvineshield.core.domain.backup.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Same reader transaction as portable graph; no source writes or evaluation/actor remapping. */
internal suspend fun captureAlertHistory(connection: PooledConnection, ownerId: Long, capturedAt: Long,
    existing: BackupTable, remainingRows: Int, remainingBytes: Long): BackupTable {
    val context=currentCoroutineContext()
    var encodedBytes=0L
    var bytes=0L
    var activeLimit=remainingBytes
    suspend fun read(sql:String,key:String?=null,columns:Int):List<List<String?>> = connection.usePrepared(sql) { s ->
        if(key==null) s.bindLong(1,ownerId) else s.bindText(1,key)
        buildList {
            while(s.step()) {
                context.ensureActive()
                check(size<100_000)
                add(List(columns) { col ->
                    if(s.isNull(col)) null else {
                        check(s.getLong(columns+col)<=1_048_576)
                        s.getText(col).also { bytes+=it.encodeToByteArray(throwOnInvalidSequence=true).size;check(bytes<=activeLimit) }
                    }
                })
            }
        }
    }
    fun select(table:String,columns:List<String>,where:String,order:String):String =
        "SELECT "+(columns+columns.map { "length(CAST($it AS BLOB))" }).joinToString(",")+" FROM $table WHERE $where ORDER BY $order"
    val streams=read(select("risk_alert_stream",listOf("stream_key","owner_id","vineyard_id","block_id","disease_id","revision","assessment_key","payload"),
        "vineyard_id IN (SELECT vineyard_id FROM vineyard WHERE user_id=?1)","stream_key COLLATE BINARY"),columns=8)
    check(streams.size<=remainingRows)
    var id=existing.rows.maxOfOrNull { (it[0] as BackupValue.Integer).value } ?: 0L
    val added=streams.map { stream ->
        check(stream[1]==ownerId.toString())
        activeLimit=minOf(remainingBytes,bytes+RiskAlertHistoryCodec.MAX_BYTES-stream.sumOf { it?.encodeToByteArray()?.size?.toLong() ?: 0L })
        val key=checkNotNull(stream[0])
        val receipts=read(select("risk_alert_receipt",listOf("stream_key","assessment_key","evidence_key","input_fingerprint","window_start","window_end","assessment_payload","input_snapshot","evaluation_id"),"stream_key=?1","assessment_key COLLATE BINARY"),key,9)
        val episodes=read(select("risk_alert_episode",listOf("stream_key","episode_no","revision","status","payload"),"stream_key=?1","episode_no"),key,5)
        val audit=read(select("risk_alert_audit",listOf("audit_id","stream_key","actor_id","acted_at","action","assessment_key","stream_revision"),"stream_key=?1","audit_id"),key,7)
        val body=RiskAlertHistoryCodec.encode(stream,receipts,episodes,audit)
        encodedBytes+=body.encodeToByteArray().size+key.encodeToByteArray().size
        check(encodedBytes<=remainingBytes)
        check(id<Long.MAX_VALUE);id++
        listOf(BackupValue.Integer(id),BackupValue.Integer(checkNotNull(stream[2]).toLong()),BackupValue.Integer(checkNotNull(stream[3]).toLong()),
            BackupValue.Integer(checkNotNull(stream[4]).toLong()),BackupValue.Integer(ownerId),BackupValue.Text(key),BackupValue.Integer(capturedAt),BackupValue.Text(body))
    }
    val consent=captureRiskConsentHistory(object:RiskAlertJournalSql {
        override suspend fun <T> statement(sql:String,block:(androidx.sqlite.SQLiteStatement)->T):T = connection.usePrepared(sql,block)
    },ownerId,minOf(100_000,remainingRows-added.size),remainingBytes-encodedBytes)
    val consentRows=consent.map { capsule ->
        val origin=capsule.origin
        check(id<Long.MAX_VALUE);id++
        encodedBytes+=capsule.body.encodeToByteArray(throwOnInvalidSequence=true).size+origin.key.encodeToByteArray(throwOnInvalidSequence=true).size
        check(encodedBytes<=remainingBytes)
        listOf(BackupValue.Integer(id),BackupValue.Integer(origin.vineyardId),BackupValue.Integer(origin.blockId),
            BackupValue.Integer(origin.diseaseId),BackupValue.Integer(origin.ownerId),BackupValue.Text(origin.key),
            BackupValue.Integer(capturedAt),BackupValue.Text(capsule.body))
    }
    val attempts=captureRiskAttemptHistory(object:RiskAlertJournalSql {
        override suspend fun <T> statement(sql:String,block:(androidx.sqlite.SQLiteStatement)->T):T = connection.usePrepared(sql,block)
    },ownerId,minOf(100_000,remainingRows-added.size-consentRows.size),remainingBytes-encodedBytes)
    val attemptRows=attempts.map {capsule ->
        val origin=capsule.origin;check(id<Long.MAX_VALUE);id++
        encodedBytes+=capsule.body.encodeToByteArray(throwOnInvalidSequence=true).size+origin.key.encodeToByteArray(throwOnInvalidSequence=true).size
        check(encodedBytes<=remainingBytes)
        listOf(BackupValue.Integer(id),BackupValue.Integer(origin.vineyardId),BackupValue.Integer(origin.blockId),
            BackupValue.Integer(origin.diseaseId),BackupValue.Integer(origin.ownerId),BackupValue.Text(origin.key),BackupValue.Integer(capturedAt),BackupValue.Text(capsule.body))
    }
    val failures=captureRiskInputFailureHistory(object:RiskAlertJournalSql {
        override suspend fun <T> statement(sql:String,block:(androidx.sqlite.SQLiteStatement)->T):T = connection.usePrepared(sql,block)
    },ownerId,minOf(100_000,remainingRows-added.size-consentRows.size-attemptRows.size),remainingBytes-encodedBytes)
    val failureRows=failures.map {capsule ->
        val origin=capsule.origin;check(id<Long.MAX_VALUE);id++
        encodedBytes+=capsule.body.encodeToByteArray(throwOnInvalidSequence=true).size+origin.key.encodeToByteArray(throwOnInvalidSequence=true).size
        check(encodedBytes<=remainingBytes)
        listOf(BackupValue.Integer(id),BackupValue.Integer(origin.vineyardId),BackupValue.Integer(origin.blockId),
            BackupValue.Integer(origin.diseaseId),BackupValue.Integer(origin.ownerId),BackupValue.Text(origin.key),BackupValue.Integer(capturedAt),BackupValue.Text(capsule.body))
    }
    return existing.copy(rows=existing.rows+added+consentRows+attemptRows+failureRows)
}

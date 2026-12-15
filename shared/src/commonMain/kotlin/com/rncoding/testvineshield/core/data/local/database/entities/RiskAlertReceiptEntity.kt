package com.rncoding.testvineshield.core.data.local.database.entities

import androidx.room.*

@Entity(tableName = "risk_alert_receipt", primaryKeys = ["stream_key", "assessment_key"],
    foreignKeys = [ForeignKey(entity = RiskAlertStreamEntity::class, parentColumns = ["stream_key"], childColumns = ["stream_key"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = DiseaseRiskEvaluationEntity::class, parentColumns = ["evaluation_id"], childColumns = ["evaluation_id"], onDelete = ForeignKey.SET_NULL)],
    indices = [Index(value = ["evaluation_id"], name = "index_risk_alert_receipt_evaluation")])
data class RiskAlertReceiptEntity(
    @ColumnInfo(name = "stream_key") val streamKey: String,
    @ColumnInfo(name = "assessment_key") val assessmentKey: String,
    @ColumnInfo(name = "evidence_key") val evidenceKey: String,
    @ColumnInfo(name = "input_fingerprint") val inputFingerprint: String,
    @ColumnInfo(name = "window_start") val windowStart: Long,
    @ColumnInfo(name = "window_end") val windowEnd: Long,
    @ColumnInfo(name = "assessment_payload") val assessmentPayload: String,
    @ColumnInfo(name = "input_snapshot") val inputSnapshot: String,
    @ColumnInfo(name = "evaluation_id") val evaluationId: Long?
)

package com.rncoding.testvineshield.core.data.local.database.entities

import androidx.room.*

@Entity(tableName = "risk_alert_audit",
    foreignKeys = [ForeignKey(entity = RiskAlertStreamEntity::class, parentColumns = ["stream_key"], childColumns = ["stream_key"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["stream_key"], name = "index_risk_alert_audit_stream")])
data class RiskAlertAuditEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "audit_id") val auditId: Long,
    @ColumnInfo(name = "stream_key") val streamKey: String,
    @ColumnInfo(name = "actor_id") val actorId: Long,
    @ColumnInfo(name = "acted_at") val actedAt: Long,
    @ColumnInfo(name = "action") val action: String,
    @ColumnInfo(name = "assessment_key") val assessmentKey: String,
    @ColumnInfo(name = "stream_revision") val streamRevision: Long
)

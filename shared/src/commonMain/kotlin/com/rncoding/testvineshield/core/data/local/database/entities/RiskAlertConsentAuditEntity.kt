package com.rncoding.testvineshield.core.data.local.database.entities

import androidx.room.*

@Entity(tableName="risk_alert_consent_audit", primaryKeys=["owner_id","vineyard_id","block_id","disease_id","model_type","revision"], foreignKeys=[ForeignKey(entity=RiskAlertConsentEntity::class, parentColumns=["owner_id","vineyard_id","block_id","disease_id","model_type"], childColumns=["owner_id","vineyard_id","block_id","disease_id","model_type"], onDelete=ForeignKey.CASCADE)])
data class RiskAlertConsentAuditEntity(
    @ColumnInfo(name="owner_id") val ownerId: Long,
    @ColumnInfo(name="vineyard_id") val vineyardId: Long,
    @ColumnInfo(name="block_id") val blockId: Long,
    @ColumnInfo(name="disease_id") val diseaseId: Long,
    @ColumnInfo(name="model_type") val modelType: String,
    @ColumnInfo(name="revision") val revision: Long,
    @ColumnInfo(name="enabled") val enabled: Long,
    @ColumnInfo(name="monitoring_start_date") val monitoringStartDate: String,
    @ColumnInfo(name="model_version") val modelVersion: String,
    @ColumnInfo(name="policy_version") val policyVersion: String,
    @ColumnInfo(name="actor_id") val actorId: Long?,
    @ColumnInfo(name="acted_at") val actedAt: Long,
    @ColumnInfo(name="action") val action: String
)

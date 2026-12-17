package com.rncoding.testvineshield.core.data.local.database.entities

import androidx.room.*

@Entity(tableName="risk_alert_consent", primaryKeys=["owner_id","vineyard_id","block_id","disease_id","model_type"], foreignKeys=[ForeignKey(entity=UserEntity::class,parentColumns=["user_id"],childColumns=["owner_id"],onDelete=ForeignKey.CASCADE), ForeignKey(entity=DiseaseRiskMonitoringConfigurationEntity::class,parentColumns=["vineyard_id","block_id","disease_id","model_type"],childColumns=["vineyard_id","block_id","disease_id","model_type"],onDelete=ForeignKey.CASCADE)], indices=[Index(value=["vineyard_id","block_id","disease_id","model_type"],name="index_risk_alert_consent_scope")])
data class RiskAlertConsentEntity(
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
    @ColumnInfo(name="updated_by") val updatedBy: Long?,
    @ColumnInfo(name="updated_at") val updatedAt: Long,
    @ColumnInfo(name="last_action") val lastAction: String
)

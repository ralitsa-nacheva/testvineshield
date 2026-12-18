package com.rncoding.testvineshield.core.data.local.database.entities
import androidx.room.*
@Entity(tableName="risk_alert_attempt",foreignKeys=[
 ForeignKey(entity=UserEntity::class,parentColumns=["user_id"],childColumns=["owner_id"],onDelete=ForeignKey.CASCADE),
 ForeignKey(entity=VineyardEntity::class,parentColumns=["vineyard_id"],childColumns=["vineyard_id"],onDelete=ForeignKey.CASCADE),
 ForeignKey(entity=BlockEntity::class,parentColumns=["block_id"],childColumns=["block_id"],onDelete=ForeignKey.CASCADE),
 ForeignKey(entity=DiseaseEntity::class,parentColumns=["disease_id"],childColumns=["disease_id"],onDelete=ForeignKey.CASCADE),
 ForeignKey(entity=DiseaseRiskEvaluationEntity::class,parentColumns=["evaluation_id"],childColumns=["evaluation_id"],onDelete=ForeignKey.SET_NULL)],
 indices=[Index(value=["owner_id","vineyard_id"],name="index_risk_attempt_owner"),Index(value=["vineyard_id"],name="index_risk_attempt_vineyard"),Index(value=["block_id"],name="index_risk_attempt_block"),Index(value=["disease_id"],name="index_risk_attempt_disease"),Index(value=["evaluation_id"],name="index_risk_attempt_evaluation")])
data class RiskAlertAttemptEntity(
    @PrimaryKey @ColumnInfo(name="capture_key") val captureKey: String,
    @ColumnInfo(name="owner_id") val ownerId: Long,
    @ColumnInfo(name="vineyard_id") val vineyardId: Long,
    @ColumnInfo(name="block_id") val blockId: Long,
    @ColumnInfo(name="disease_id") val diseaseId: Long,
    @ColumnInfo(name="model_type") val modelType: String,
    @ColumnInfo(name="model_version") val modelVersion: String,
    @ColumnInfo(name="policy_version") val policyVersion: String,
    @ColumnInfo(name="consent_revision") val consentRevision: Long,
    @ColumnInfo(name="captured_at") val capturedAt: Long,
    @ColumnInfo(name="calculated_at") val calculatedAt: Long,
    @ColumnInfo(name="window_start") val windowStart: Long,
    @ColumnInfo(name="window_end") val windowEnd: Long,
    @ColumnInfo(name="input_snapshot") val inputSnapshot: String,
    @ColumnInfo(name="source_snapshot") val sourceSnapshot: String,
    @ColumnInfo(name="previous_state_type") val previousStateType: String?,
    @ColumnInfo(name="previous_state_payload") val previousStatePayload: String?,
    @ColumnInfo(name="revision") val revision: Long,
    @ColumnInfo(name="outcome") val outcome: String,
    @ColumnInfo(name="finished_at") val finishedAt: Long?,
    @ColumnInfo(name="evaluation_id") val evaluationId: Long?
)

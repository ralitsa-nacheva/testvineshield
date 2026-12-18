package com.rncoding.testvineshield.core.data.local.database.entities
import androidx.room.*
@Entity(tableName="risk_input_failure",foreignKeys=[
 ForeignKey(entity=UserEntity::class,parentColumns=["user_id"],childColumns=["owner_id"],onDelete=ForeignKey.CASCADE),
 ForeignKey(entity=UserEntity::class,parentColumns=["user_id"],childColumns=["actor_id"],onDelete=ForeignKey.CASCADE),
 ForeignKey(entity=VineyardEntity::class,parentColumns=["vineyard_id"],childColumns=["vineyard_id"],onDelete=ForeignKey.CASCADE),
 ForeignKey(entity=BlockEntity::class,parentColumns=["block_id"],childColumns=["block_id"],onDelete=ForeignKey.CASCADE),
 ForeignKey(entity=DiseaseEntity::class,parentColumns=["disease_id"],childColumns=["disease_id"],onDelete=ForeignKey.CASCADE)],indices=[
Index(value=["owner_id","vineyard_id"],name="index_risk_failure_owner"),Index(value=["vineyard_id"],name="index_risk_failure_vineyard"),Index(value=["block_id"],name="index_risk_failure_block"),Index(value=["disease_id"],name="index_risk_failure_disease"),Index(value=["actor_id"],name="index_risk_failure_actor")])
data class RiskInputFailureEntity(
    @PrimaryKey @ColumnInfo(name="failure_key") val failureKey: String,
    @ColumnInfo(name="owner_id") val ownerId: Long,
    @ColumnInfo(name="vineyard_id") val vineyardId: Long,
    @ColumnInfo(name="block_id") val blockId: Long,
    @ColumnInfo(name="disease_id") val diseaseId: Long,
    @ColumnInfo(name="model_type") val modelType: String,
    @ColumnInfo(name="model_version") val modelVersion: String,
    @ColumnInfo(name="policy_version") val policyVersion: String,
    @ColumnInfo(name="calculated_at") val calculatedAt: Long,
    @ColumnInfo(name="recorded_at") val recordedAt: Long,
    @ColumnInfo(name="reason") val reason: String,
    @ColumnInfo(name="window_start") val windowStart: Long?,
    @ColumnInfo(name="window_end") val windowEnd: Long?,
    @ColumnInfo(name="source_snapshot") val sourceSnapshot: String,
    @ColumnInfo(name="previous_state_type") val previousStateType: String?,
    @ColumnInfo(name="previous_state_payload") val previousStatePayload: String?,
    @ColumnInfo(name="actor_id") val actorId: Long,
    @ColumnInfo(name="effect") val effect: String
)

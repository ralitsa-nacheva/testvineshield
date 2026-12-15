package com.rncoding.testvineshield.core.data.local.database.entities

import androidx.room.*

@Entity(tableName = "risk_alert_stream", primaryKeys = ["stream_key"],
    foreignKeys = [ForeignKey(entity = VineyardEntity::class, parentColumns = ["vineyard_id"], childColumns = ["vineyard_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = BlockEntity::class, parentColumns = ["block_id"], childColumns = ["block_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = DiseaseEntity::class, parentColumns = ["disease_id"], childColumns = ["disease_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["owner_id"], name = "index_risk_alert_stream_owner"), Index(value = ["vineyard_id"], name = "index_risk_alert_stream_vineyard"), Index(value = ["block_id"], name = "index_risk_alert_stream_block"), Index(value = ["disease_id"], name = "index_risk_alert_stream_disease")])
data class RiskAlertStreamEntity(
    @ColumnInfo(name = "stream_key") val streamKey: String,
    @ColumnInfo(name = "owner_id") val ownerId: Long,
    @ColumnInfo(name = "vineyard_id") val vineyardId: Long,
    @ColumnInfo(name = "block_id") val blockId: Long,
    @ColumnInfo(name = "disease_id") val diseaseId: Long,
    @ColumnInfo(name = "revision") val revision: Long,
    @ColumnInfo(name = "assessment_key") val assessmentKey: String,
    @ColumnInfo(name = "payload") val payload: String
)

package com.rncoding.testvineshield.core.data.local.database.entities

import androidx.room.*

@Entity(tableName = "risk_alert_archive",
    foreignKeys = [ForeignKey(entity = VineyardEntity::class, parentColumns = ["vineyard_id"], childColumns = ["vineyard_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = BlockEntity::class, parentColumns = ["block_id"], childColumns = ["block_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = DiseaseEntity::class, parentColumns = ["disease_id"], childColumns = ["disease_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["vineyard_id"], name = "index_risk_alert_archive_vineyard"), Index(value = ["block_id"], name = "index_risk_alert_archive_block"), Index(value = ["disease_id"], name = "index_risk_alert_archive_disease")])
data class RiskAlertArchiveEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "archive_id") val archiveId: Long,
    @ColumnInfo(name = "vineyard_id") val vineyardId: Long,
    @ColumnInfo(name = "block_id") val blockId: Long,
    @ColumnInfo(name = "disease_id") val diseaseId: Long,
    @ColumnInfo(name = "source_owner_id") val sourceOwnerId: Long,
    @ColumnInfo(name = "source_stream_key") val sourceStreamKey: String,
    @ColumnInfo(name = "captured_at") val capturedAt: Long,
    @ColumnInfo(name = "journal_payload") val journalPayload: String
)

package com.rncoding.testvineshield.core.data.local.database.entities

import androidx.room.*

@Entity(tableName = "risk_alert_episode", primaryKeys = ["stream_key", "episode_no"],
    foreignKeys = [ForeignKey(entity = RiskAlertStreamEntity::class, parentColumns = ["stream_key"], childColumns = ["stream_key"], onDelete = ForeignKey.CASCADE)])
data class RiskAlertEpisodeEntity(
    @ColumnInfo(name = "stream_key") val streamKey: String,
    @ColumnInfo(name = "episode_no") val episodeNo: Long,
    @ColumnInfo(name = "revision") val revision: Long,
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "payload") val payload: String
)

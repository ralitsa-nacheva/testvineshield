package com.rncoding.testvineshield.core.data.local.database.entities

import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.rncoding.testvineshield.core.domain.datamodels.enums.PhenologicalStage

@Entity(tableName = "symptom", foreignKeys = [ForeignKey(entity = WorkspaceEntity::class, parentColumns = ["workspace_id"], childColumns = ["workspace_id"], onDelete = ForeignKey.RESTRICT)], indices = [Index("workspace_id")])
data class SymptomEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "symptom_id")
    val symptomId: Long,
    @ColumnInfo(name = "code")
    val code: String?,
    val name: String,
    @ColumnInfo(name = "plant_part")
    val plantPart: String,
    @ColumnInfo(name = "phenological_stage")
    val phenologicalStage: PhenologicalStage,
    val notes: String,
    @ColumnInfo(name = "workspace_id", defaultValue = "NULL") val workspaceId: Long? = null,
    @ColumnInfo(name = "is_predefined", defaultValue = "0") val isPredefined: Boolean = false
)
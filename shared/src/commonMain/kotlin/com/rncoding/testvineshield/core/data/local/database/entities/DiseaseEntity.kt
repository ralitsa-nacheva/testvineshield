package com.rncoding.testvineshield.core.data.local.database.entities

import androidx.room.ForeignKey
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Index

@Entity(tableName = "disease", foreignKeys = [ForeignKey(entity = WorkspaceEntity::class, parentColumns = ["workspace_id"], childColumns = ["workspace_id"], onDelete = ForeignKey.RESTRICT)],
        indices = [Index("workspace_id"),
    Index(
        value = ["code", "workspace_id"],
        unique = true
    )
])
data class DiseaseEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "disease_id")
    val diseaseId: Long,
    @ColumnInfo(name = "code")
    val code: String?,
    val name: String,
    val description: String,
    val vectors: String,
    val factors: String,
    @ColumnInfo(name = "treatment_suggestion")
    val treatmentSuggestion: String,
    @ColumnInfo(name = "is_predefined", defaultValue = "0")
    val isPredefined: Boolean = false,
    @ColumnInfo(name = "workspace_id", defaultValue = "NULL") val workspaceId: Long? = null
)
package com.rncoding.testvineshield.core.data.local.database.entities

import androidx.room.*

/** Business identity is separate from authentication. A deleted account leaves an inaccessible scope. */
@Entity(tableName = "workspace", foreignKeys = [ForeignKey(
    entity = UserEntity::class, parentColumns = ["user_id"], childColumns = ["owner_user_id"],
    onDelete = ForeignKey.SET_NULL
)], indices = [Index(value = ["owner_user_id"], unique = true)])
data class WorkspaceEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "workspace_id") val workspaceId: Long = 0,
    @ColumnInfo(name = "owner_user_id") val ownerUserId: Long?
)

package com.zenread.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.zenread.core.model.BookGroup

/**
 * A shelf group (分组). [uuid] is the global id used by sync. Books point at it through
 * [BookEntity.groupUuid]; there is no foreign key, because sync may deliver a book's
 * membership before the group itself. A book whose group does not exist counts as ungrouped.
 * Added in schema v5. Since v10 groups nest as folders: [parentUuid] is the containing group
 * (null: top level), again without a foreign key, with its own sync clock [parentUpdatedAt].
 */
@Entity(tableName = "book_groups")
data class BookGroupEntity(
    @PrimaryKey val uuid: String,
    val name: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    /** Sync clock of the group row (its name). */
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "parent_uuid") val parentUuid: String? = null,
    /** Sync clock of [parentUuid]; 0 until the group was first moved (or created inside another). */
    @ColumnInfo(name = "parent_updated_at", defaultValue = "0") val parentUpdatedAt: Long = 0,
)

fun BookGroupEntity.asModel() = BookGroup(id = uuid, name = name, createdAt = createdAt, parentId = parentUuid)

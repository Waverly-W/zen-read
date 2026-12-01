package com.zenread.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A tag (schema v8). The name is the tag's identity on every device, so tags need no sync
 * id of their own; names compare case-insensitively (ASCII, SQLite `NOCASE`).
 */
@Entity(tableName = "tags")
data class TagEntity(
    @PrimaryKey @ColumnInfo(collate = ColumnInfo.NOCASE) val name: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** Which tags an annotation carries. Deleted with the annotation and with the tag. */
@Entity(
    tableName = "annotation_tags",
    primaryKeys = ["annotation_id", "tag"],
    foreignKeys = [
        ForeignKey(
            entity = AnnotationEntity::class,
            parentColumns = ["id"],
            childColumns = ["annotation_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TagEntity::class,
            parentColumns = ["name"],
            childColumns = ["tag"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["tag"])],
)
data class AnnotationTagEntity(
    @ColumnInfo(name = "annotation_id") val annotationId: Long,
    @ColumnInfo(collate = ColumnInfo.NOCASE) val tag: String,
)

/** A tag as shown: the canonical spelling from `tags`. */
data class AnnotationTagRow(
    @ColumnInfo(name = "annotation_id") val annotationId: Long,
    val name: String,
)

/** A tag with the number of annotations carrying it. */
data class TagUsageRow(val name: String, val count: Int)

/** A book id, title and privacy, for searching annotations by book title. */
data class BookTitleRow(val id: Long, val title: String, val hidden: Boolean)

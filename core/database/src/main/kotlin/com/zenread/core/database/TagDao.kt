package com.zenread.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** Annotation tags (schema v8). Used by `AnnotationRepository` and the sync engine. */
@Dao
interface TagDao {
    /** Every annotation's tags in their canonical spelling, sorted by annotation. */
    @Query(
        "SELECT at.annotation_id, t.name FROM annotation_tags at JOIN tags t ON t.name = at.tag " +
            "ORDER BY at.annotation_id",
    )
    fun observeLinks(): Flow<List<AnnotationTagRow>>

    @Query(
        "SELECT at.annotation_id, t.name FROM annotation_tags at JOIN tags t ON t.name = at.tag " +
            "JOIN annotations a ON a.id = at.annotation_id WHERE a.book_id = :bookId",
    )
    fun observeLinksForBook(bookId: Long): Flow<List<AnnotationTagRow>>

    /** Tags in use with their annotation counts, most used first. */
    @Query(
        "SELECT t.name AS name, COUNT(*) AS count FROM tags t JOIN annotation_tags at ON at.tag = t.name " +
            "GROUP BY t.name ORDER BY count DESC, t.name",
    )
    fun observeUsage(): Flow<List<TagUsageRow>>

    @Query("SELECT name FROM tags")
    suspend fun names(): List<String>

    /** Stored tags of one annotation, as written (not canonicalized), for sync records. */
    @Query("SELECT tag FROM annotation_tags WHERE annotation_id = :annotationId")
    suspend fun rawTags(annotationId: Long): List<String>

    /** Every stored link, as written, for sync snapshots. */
    @Query("SELECT annotation_id, tag AS name FROM annotation_tags")
    suspend fun rawLinks(): List<AnnotationTagRow>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTags(tags: List<TagEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLinks(links: List<AnnotationTagEntity>)

    @Query("DELETE FROM annotation_tags WHERE annotation_id = :annotationId")
    suspend fun deleteLinks(annotationId: Long)

    @Query("UPDATE annotations SET tags_updated_at = :updatedAt WHERE id = :annotationId")
    suspend fun setTagsClock(annotationId: Long, updatedAt: Long)

    /** Removes tags no annotation carries any more. */
    @Query("DELETE FROM tags WHERE name NOT IN (SELECT tag FROM annotation_tags)")
    suspend fun pruneUnused()

    /**
     * Replaces the annotation's tags with [tags] (already normalized) and stamps their clock.
     * The sync engine passes the remote clock; local edits pass the current time.
     */
    @Transaction
    suspend fun replaceTags(annotationId: Long, tags: List<String>, updatedAt: Long) {
        deleteLinks(annotationId)
        if (tags.isNotEmpty()) {
            insertTags(tags.map { TagEntity(it, updatedAt) })
            insertLinks(tags.map { AnnotationTagEntity(annotationId, it) })
        }
        setTagsClock(annotationId, updatedAt)
        pruneUnused()
    }
}

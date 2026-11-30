package com.zenread.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** Shelf groups and which group each book is in. Writes record what sync needs. */
@Dao
interface BookGroupDao {
    @Query("SELECT * FROM book_groups ORDER BY created_at, uuid")
    fun observeAll(): Flow<List<BookGroupEntity>>

    @Query("SELECT * FROM book_groups WHERE uuid = :uuid")
    suspend fun get(uuid: String): BookGroupEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(group: BookGroupEntity)

    @Query("UPDATE book_groups SET name = :name, updated_at = :now WHERE uuid = :uuid")
    suspend fun rename(uuid: String, name: String, now: Long)

    /** Moves books into [groupUuid], or out of any group when null. */
    @Query("UPDATE books SET group_uuid = :groupUuid, group_updated_at = :now WHERE id IN (:bookIds)")
    suspend fun setGroup(bookIds: List<Long>, groupUuid: String?, now: Long)

    /**
     * Deletes the group, records a tombstone so the deletion syncs, and takes its books out of
     * it (they stay in the library).
     */
    @Transaction
    suspend fun delete(uuid: String, now: Long) {
        insertTombstone(SyncTombstoneEntity(SyncTombstoneEntity.KIND_GROUP, uuid, now))
        clearGroup(uuid, now)
        deleteRow(uuid)
    }

    @Query("UPDATE books SET group_uuid = NULL, group_updated_at = :now WHERE group_uuid = :uuid")
    suspend fun clearGroup(uuid: String, now: Long)

    @Query("DELETE FROM book_groups WHERE uuid = :uuid")
    suspend fun deleteRow(uuid: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTombstone(tombstone: SyncTombstoneEntity)
}

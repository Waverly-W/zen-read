package com.zenread.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** Shelf groups (folders), how they nest, and which group each book is in. Writes record what sync needs. */
@Dao
interface BookGroupDao {
    @Query("SELECT * FROM book_groups ORDER BY created_at, uuid")
    fun observeAll(): Flow<List<BookGroupEntity>>

    @Query("SELECT * FROM book_groups WHERE uuid = :uuid")
    suspend fun get(uuid: String): BookGroupEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(group: BookGroupEntity)

    /** The oldest group named exactly [name] inside [parentUuid] (null: the top level). */
    @Query("SELECT * FROM book_groups WHERE name = :name AND parent_uuid IS :parentUuid ORDER BY created_at, uuid LIMIT 1")
    suspend fun findByName(name: String, parentUuid: String?): BookGroupEntity?

    @Query("UPDATE book_groups SET name = :name, updated_at = :now WHERE uuid = :uuid")
    suspend fun rename(uuid: String, name: String, now: Long)

    /** Moves books into [groupUuid], or out of any group when null; at most [MAX_BOUND_IDS], see [setGroupAll]. */
    @Query("UPDATE books SET group_uuid = :groupUuid, group_updated_at = :now WHERE id IN (:bookIds)")
    suspend fun setGroup(bookIds: List<Long>, groupUuid: String?, now: Long): Int

    /** [setGroup] for any number of books in one transaction. Returns how many there were. */
    @Transaction
    suspend fun setGroupAll(bookIds: List<Long>, groupUuid: String?, now: Long): Int =
        bookIds.chunked(MAX_BOUND_IDS).sumOf { setGroup(it, groupUuid, now) }

    /** Adds [group] and moves the books into it, in one transaction. Returns how many books there were. */
    @Transaction
    suspend fun insertWithBooks(group: BookGroupEntity, bookIds: List<Long>, now: Long): Int {
        insert(group)
        return setGroupAll(bookIds, group.uuid, now)
    }

    /** Moves the group into [parentUuid], or to the top level when null. */
    @Query("UPDATE book_groups SET parent_uuid = :parentUuid, parent_updated_at = :now WHERE uuid = :uuid")
    suspend fun setParent(uuid: String, parentUuid: String?, now: Long)

    /**
     * Moves group [uuid] into [parentUuid] (null: the top level), reading its ancestors and
     * writing in one transaction. Refused (false) when the group is gone, or when that would put
     * it inside itself or one of its own subfolders; true when it moved or was already there.
     */
    @Transaction
    suspend fun moveGroup(uuid: String, parentUuid: String?, now: Long): Boolean {
        val current = get(uuid) ?: return false
        if (current.parentUuid == parentUuid) return true
        // Walk up from the new parent; reaching the group means a loop. [seen] stops at stored loops.
        var cursor: String? = parentUuid
        val seen = HashSet<String>()
        while (cursor != null && seen.add(cursor)) {
            if (cursor == uuid) return false
            cursor = get(cursor)?.parentUuid
        }
        setParent(uuid, parentUuid, now)
        return true
    }

    /**
     * Deletes the group and records a tombstone so the deletion syncs. What it held, books and
     * folders, moves up into its parent (the top level for a top-level group); nothing is lost.
     */
    @Transaction
    suspend fun delete(uuid: String, now: Long) {
        val parent = get(uuid)?.parentUuid?.takeIf { it != uuid }
        insertTombstone(SyncTombstoneEntity(SyncTombstoneEntity.KIND_GROUP, uuid, now))
        reparentBooks(uuid, parent, now)
        reparentGroups(uuid, parent, now)
        deleteRow(uuid)
    }

    @Query("UPDATE books SET group_uuid = :parent, group_updated_at = :now WHERE group_uuid = :uuid")
    suspend fun reparentBooks(uuid: String, parent: String?, now: Long)

    @Query("UPDATE book_groups SET parent_uuid = :parent, parent_updated_at = :now WHERE parent_uuid = :uuid")
    suspend fun reparentGroups(uuid: String, parent: String?, now: Long)

    @Query("DELETE FROM book_groups WHERE uuid = :uuid")
    suspend fun deleteRow(uuid: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTombstone(tombstone: SyncTombstoneEntity)
}

package com.zenread.data.library

import com.zenread.core.database.BookGroupDao
import com.zenread.core.database.BookGroupEntity
import com.zenread.core.database.asModel
import com.zenread.core.model.BookGroup
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Shelf folders (文件夹; "groups" in storage and sync), which nest. Every write carries the time
 * it was made, which sync uses as its clock.
 */
@Singleton
class BookGroupRepository @Inject constructor(
    private val dao: BookGroupDao,
) {
    /** Oldest first, so a group keeps its place. */
    fun observeGroups(): Flow<List<BookGroup>> = dao.observeAll().map { list -> list.map { it.asModel() } }

    /**
     * Creates a folder named [name] (trimmed, at most [MAX_NAME_LENGTH] characters) inside
     * [parentId], or at the top level when null.
     */
    suspend fun create(name: String, parentId: String? = null): BookGroup {
        val now = System.currentTimeMillis()
        val entity = BookGroupEntity(
            uuid = UUID.randomUUID().toString(),
            name = cleanName(name),
            createdAt = now,
            updatedAt = now,
            parentUuid = parentId,
            parentUpdatedAt = if (parentId != null) now else 0,
        )
        dao.insert(entity)
        return entity.asModel()
    }

    /**
     * Moves folder [id] into [parentId] (null: the top level). Refused (false) when that would
     * put a folder inside itself or one of its own subfolders.
     */
    suspend fun moveFolder(id: String, parentId: String?): Boolean {
        val current = dao.get(id) ?: return false
        if (current.parentUuid == parentId) return true
        if (parentId != null) {
            var cursor: String? = parentId
            val seen = HashSet<String>()
            while (cursor != null && seen.add(cursor)) {
                if (cursor == id) return false
                cursor = dao.get(cursor)?.parentUuid
            }
        }
        dao.setParent(id, parentId, System.currentTimeMillis())
        return true
    }

    suspend fun rename(id: String, name: String) {
        val clean = cleanName(name)
        if (dao.get(id)?.name == clean) return
        dao.rename(id, clean, System.currentTimeMillis())
    }

    /** Deletes the folder; its books and subfolders move up into its parent folder. */
    suspend fun delete(id: String) = dao.delete(id, System.currentTimeMillis())

    /** Puts the books in group [groupId], or in none when null. */
    suspend fun move(bookIds: List<Long>, groupId: String?) {
        if (bookIds.isNotEmpty()) dao.setGroup(bookIds, groupId, System.currentTimeMillis())
    }

    companion object {
        const val MAX_NAME_LENGTH = 30

        fun cleanName(name: String): String {
            val clean = name.trim().replace(Regex("\\s+"), " ").take(MAX_NAME_LENGTH)
            require(clean.isNotEmpty()) { "Group name is blank" }
            return clean
        }
    }
}

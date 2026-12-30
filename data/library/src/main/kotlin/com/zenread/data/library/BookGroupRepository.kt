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

    suspend fun get(id: String): BookGroup? = dao.get(id)?.asModel()

    /**
     * Creates a folder named [name] (trimmed, at most [MAX_NAME_LENGTH] characters) inside
     * [parentId], or at the top level when null.
     */
    suspend fun create(name: String, parentId: String? = null): BookGroup {
        val entity = newGroup(name, parentId, System.currentTimeMillis())
        dao.insert(entity)
        return entity.asModel()
    }

    private fun newGroup(name: String, parentId: String?, now: Long) = BookGroupEntity(
        uuid = UUID.randomUUID().toString(),
        name = cleanName(name),
        createdAt = now,
        updatedAt = now,
        parentUuid = parentId,
        parentUpdatedAt = if (parentId != null) now else 0,
    )

    /**
     * The folder named [name] (cleaned as by [create]) inside [parentId], created when there is
     * none: importing a folder twice fills the same shelf folder (docs/folder-import.md §2.3).
     */
    suspend fun findOrCreate(name: String, parentId: String?): BookGroup {
        val clean = cleanName(name)
        return dao.findByName(clean, parentId)?.asModel() ?: create(clean, parentId)
    }

    /**
     * Moves folder [id] into [parentId] (null: the top level). Refused (false) when that would
     * put a folder inside itself or one of its own subfolders.
     */
    suspend fun moveFolder(id: String, parentId: String?): Boolean =
        dao.moveGroup(id, parentId, System.currentTimeMillis())

    suspend fun rename(id: String, name: String) {
        val clean = cleanName(name)
        if (dao.get(id)?.name == clean) return
        dao.rename(id, clean, System.currentTimeMillis())
    }

    /** Deletes the folder; its books and subfolders move up into its parent folder. */
    suspend fun delete(id: String) = dao.delete(id, System.currentTimeMillis())

    /** Puts the books in group [groupId], or in none when null, in one transaction. Returns how many there were. */
    suspend fun move(bookIds: List<Long>, groupId: String?): Int =
        if (bookIds.isEmpty()) 0 else dao.setGroupAll(bookIds, groupId, System.currentTimeMillis())

    /** [create] and [move] in one transaction. Returns how many books were moved. */
    suspend fun moveToNew(bookIds: List<Long>, name: String, parentId: String?): Int {
        val now = System.currentTimeMillis()
        return dao.insertWithBooks(newGroup(name, parentId, now), bookIds, now)
    }

    companion object {
        const val MAX_NAME_LENGTH = 30

        private val WHITESPACE = Regex("\\s+")

        fun cleanName(name: String): String {
            val clean = name.trim().replace(WHITESPACE, " ").take(MAX_NAME_LENGTH)
            require(clean.isNotEmpty()) { "Group name is blank" }
            return clean
        }
    }
}

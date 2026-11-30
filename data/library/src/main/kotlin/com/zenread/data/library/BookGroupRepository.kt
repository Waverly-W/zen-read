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

/** Shelf groups (分组). Every write carries the time it was made, which sync uses as its clock. */
@Singleton
class BookGroupRepository @Inject constructor(
    private val dao: BookGroupDao,
) {
    /** Oldest first, so a group keeps its place. */
    fun observeGroups(): Flow<List<BookGroup>> = dao.observeAll().map { list -> list.map { it.asModel() } }

    /** Creates a group named [name] (trimmed, at most [MAX_NAME_LENGTH] characters). */
    suspend fun create(name: String): BookGroup {
        val now = System.currentTimeMillis()
        val entity = BookGroupEntity(UUID.randomUUID().toString(), cleanName(name), now, now)
        dao.insert(entity)
        return entity.asModel()
    }

    suspend fun rename(id: String, name: String) {
        val clean = cleanName(name)
        if (dao.get(id)?.name == clean) return
        dao.rename(id, clean, System.currentTimeMillis())
    }

    /** Deletes the group; its books stay in the library, ungrouped. */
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

package com.zenread.data.ai.lookup

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * A cached glossary (`ai_lookup.db`). One row per book and generation boundary; a cache, so
 * schema changes simply drop it. [entries] is JSON (`[{name, kind, note}]`).
 */
@Entity(tableName = "glossaries", primaryKeys = ["bookId", "boundaryCfi"])
data class GlossaryEntity(
    val bookId: Long,
    val boundaryCfi: String,
    val fraction: Float,
    /** Reply language the entries were written in. */
    val language: String,
    val entries: String,
    val createdAt: Long,
)

@Dao
interface GlossaryDao {
    @Query("SELECT * FROM glossaries WHERE bookId = :bookId ORDER BY createdAt DESC")
    suspend fun forBook(bookId: Long): List<GlossaryEntity>

    @Query("SELECT * FROM glossaries WHERE bookId = :bookId ORDER BY createdAt DESC")
    fun observeForBook(bookId: Long): Flow<List<GlossaryEntity>>

    @Upsert
    suspend fun upsert(glossary: GlossaryEntity)

    @Query("DELETE FROM glossaries WHERE bookId = :bookId AND boundaryCfi = :boundaryCfi")
    suspend fun delete(bookId: Long, boundaryCfi: String)
}

/** Separate from `ai.db` so lookup can evolve without migrating conversations. */
@Database(entities = [GlossaryEntity::class], version = 1, exportSchema = true)
abstract class LookupDatabase : RoomDatabase() {
    abstract fun glossaries(): GlossaryDao
}

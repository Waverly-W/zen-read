package com.zenread.data.tts.roles

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Worked-out text ([AttributedText]); [lines] is JSON. */
@Entity(tableName = "attributed_texts", indices = [Index("bookId", "section")])
data class AttributedTextEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: Long,
    val section: Int,
    val text: String,
    val lines: String,
    val createdAt: Long,
)

@Entity(tableName = "cast_members", primaryKeys = ["bookId", "name"])
data class CastMemberEntity(
    val bookId: Long,
    val name: String,
    val gender: String,
    val ordinal: Int,
    val firstSection: Int,
    val heard: Boolean,
    /** Order in the book's cast. */
    val position: Int,
)

/** Voices the reader picked; the only thing here that cannot be worked out again. */
@Entity(tableName = "cast_voices", primaryKeys = ["bookId", "name", "engine"])
data class CastVoiceEntity(val bookId: Long, val name: String, val engine: String, val voice: String)

@Dao
interface CastDao {
    @Query("SELECT * FROM attributed_texts WHERE bookId = :bookId AND section IN (:sections) ORDER BY id")
    suspend fun texts(bookId: Long, sections: Collection<Int>): List<AttributedTextEntity>

    @Upsert
    suspend fun addTexts(texts: List<AttributedTextEntity>)

    /** Forgets the text of all but the [keep] books worked on last. */
    @Query(
        "DELETE FROM attributed_texts WHERE bookId NOT IN " +
            "(SELECT bookId FROM attributed_texts GROUP BY bookId ORDER BY MAX(id) DESC LIMIT :keep)",
    )
    suspend fun pruneTexts(keep: Int)

    @Query("SELECT * FROM cast_members WHERE bookId = :bookId ORDER BY position")
    fun members(bookId: Long): Flow<List<CastMemberEntity>>

    @Upsert
    suspend fun saveMembers(members: List<CastMemberEntity>)

    @Query("UPDATE cast_members SET heard = 1 WHERE bookId = :bookId AND name = :name")
    suspend fun markHeard(bookId: Long, name: String)

    @Query("SELECT * FROM cast_voices WHERE bookId = :bookId")
    fun voices(bookId: Long): Flow<List<CastVoiceEntity>>

    @Upsert
    suspend fun saveVoice(voice: CastVoiceEntity)

    @Query("DELETE FROM attributed_texts WHERE bookId = :bookId")
    suspend fun deleteTexts(bookId: Long)

    @Query("UPDATE cast_members SET firstSection = :section WHERE bookId = :bookId AND name = :name")
    suspend fun setFirstSection(bookId: Long, name: String, section: Int)

    @Query("DELETE FROM cast_voices WHERE bookId = :bookId AND name = :name AND engine = :engine")
    suspend fun deleteVoice(bookId: Long, name: String, engine: String)
}

/** `tts_cast.db`: who speaks in each book, and with which voice (docs/multi-voice.md). */
@Database(entities = [AttributedTextEntity::class, CastMemberEntity::class, CastVoiceEntity::class], version = 1, exportSchema = true)
abstract class CastDatabase : RoomDatabase() {
    abstract fun cast(): CastDao
}

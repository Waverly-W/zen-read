package com.zenread.data.ai.comments

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Per-book switch and overrides (§10). User data. */
@Entity(tableName = "book_ai_comments")
data class BookCommentsEntity(
    @PrimaryKey val fileHash: String,
    val bookId: Long,
    val enabled: Boolean,
    /** Null: the global default. */
    val lookahead: Int? = null,
    val density: String? = null,
    val castVersion: Int = 0,
    val updatedAt: Long,
)

/** One persona in a book's circle (§6.2). */
@Entity(tableName = "book_cast", primaryKeys = ["fileHash", "personaId"])
data class CastEntity(
    val fileHash: String,
    val personaId: Int,
    val regular: Boolean,
    val weight: Double = 1.0,
    val blocked: Boolean = false,
)

/** Rolling story memory (§4.1). A cache. */
@Entity(tableName = "book_memory")
data class BookMemoryEntity(
    @PrimaryKey val fileHash: String,
    /** [StoryCard] JSON. */
    val card: String,
    val farSummary: String,
    /** Last section folded into [farSummary]; -1 for none. */
    val farUntil: Int,
    /** [farSummary] and [card] came from a text sample, not chapter by chapter. */
    val coarse: Boolean,
    val updatedAt: Long,
)

/** Generation state of one chapter (spine section). A cache. */
@Entity(tableName = "chapter_state", primaryKeys = ["fileHash", "section"])
data class ChapterStateEntity(
    val fileHash: String,
    val section: Int,
    val status: String,
    val title: String = "",
    val summary: String = "",
    val chars: Int = 0,
    /** [CommentAllocator.topMean] of the chapter, for later chapters' relative heat. */
    val topMean: Double = 0.0,
    val version: Int = 0,
    val model: String? = null,
    val comments: Int = 0,
    val inputTokens: Long = 0,
    val cachedTokens: Long = 0,
    val outputTokens: Long = 0,
    val error: String? = null,
    val updatedAt: Long,
) {
    companion object {
        const val DONE = "done"
        const val FALLBACK = "fallback"
        const val FAILED = "failed"
        /** Too short to comment on; still counts as summarised. */
        const val SKIPPED = "skipped"
    }
}

/**
 * One comment (§10). The persona's name, level and avatar are copied in so a comment still shows
 * correctly if the persona assets change. [authorId] is the persona id, or [ME] for the reader.
 */
@Entity(
    tableName = "comment",
    indices = [Index(value = ["fileHash", "section"])],
)
data class CommentEntity(
    @PrimaryKey val id: String,
    val fileHash: String,
    val section: Int,
    /** Paragraph index in the chapter and its CFI (start of the paragraph). */
    val paragraph: Int,
    val paragraphCfi: String,
    /** Sentence offsets into the paragraph's normalized text, and the sentence itself. */
    val start: Int,
    val end: Int,
    val sentence: String,
    val sentenceHash: Long,
    val authorId: Int,
    val nick: String,
    val level: Int,
    val avatarSeed: Int,
    val text: String,
    val type: String,
    val likes: Int,
    val liked: Boolean = false,
    val filler: Boolean = false,
    val hidden: Boolean = false,
    /** Book fraction at the sentence, shown as "读到 37% 时". */
    val fraction: Float,
    val version: Int,
    val createdAt: Long,
) {
    companion object {
        const val ME = -1
    }
}

/** Spending per local day (§9). A cache. */
@Entity(tableName = "budget_ledger")
data class LedgerEntity(
    @PrimaryKey val day: Long,
    val comments: Int,
    val inputTokens: Long,
    val cachedTokens: Long,
    val outputTokens: Long,
)

/** Comment count per paragraph, for the bubbles. */
data class ParagraphCount(val paragraph: Int, val paragraphCfi: String, val count: Int)

@Dao
interface CommentsDao {
    @Query("SELECT * FROM book_ai_comments WHERE fileHash = :fileHash")
    fun observeBook(fileHash: String): Flow<BookCommentsEntity?>

    @Query("SELECT * FROM book_ai_comments WHERE fileHash = :fileHash")
    suspend fun book(fileHash: String): BookCommentsEntity?

    @Upsert
    suspend fun upsertBook(book: BookCommentsEntity)

    @Query("SELECT * FROM book_cast WHERE fileHash = :fileHash")
    suspend fun cast(fileHash: String): List<CastEntity>

    @Upsert
    suspend fun upsertCast(cast: List<CastEntity>)

    @Query("DELETE FROM book_cast WHERE fileHash = :fileHash")
    suspend fun deleteCast(fileHash: String)

    @Query("SELECT * FROM book_memory WHERE fileHash = :fileHash")
    suspend fun memory(fileHash: String): BookMemoryEntity?

    @Upsert
    suspend fun upsertMemory(memory: BookMemoryEntity)

    @Query("SELECT * FROM chapter_state WHERE fileHash = :fileHash AND section = :section")
    suspend fun chapter(fileHash: String, section: Int): ChapterStateEntity?

    @Query("SELECT * FROM chapter_state WHERE fileHash = :fileHash ORDER BY section")
    suspend fun chapters(fileHash: String): List<ChapterStateEntity>

    @Query("SELECT * FROM chapter_state WHERE fileHash = :fileHash")
    fun observeChapters(fileHash: String): Flow<List<ChapterStateEntity>>

    @Query("SELECT * FROM book_ai_comments WHERE enabled = 1")
    fun observeEnabledBooks(): Flow<List<BookCommentsEntity>>

    @Query("SELECT * FROM chapter_state WHERE fileHash IN (SELECT fileHash FROM book_ai_comments WHERE enabled = 1) ORDER BY section")
    fun observeEnabledChapters(): Flow<List<ChapterStateEntity>>

    @Upsert
    suspend fun upsertChapter(chapter: ChapterStateEntity)

    @Query("SELECT * FROM comment WHERE fileHash = :fileHash AND section = :section AND hidden = 0 ORDER BY paragraph, start, likes DESC")
    fun observeSection(fileHash: String, section: Int): Flow<List<CommentEntity>>

    @Query(
        "SELECT paragraph, paragraphCfi, COUNT(*) AS count FROM comment " +
            "WHERE fileHash = :fileHash AND section = :section AND hidden = 0 GROUP BY paragraph, paragraphCfi",
    )
    fun observeCounts(fileHash: String, section: Int): Flow<List<ParagraphCount>>

    @Upsert
    suspend fun insertComments(comments: List<CommentEntity>)

    /** Regenerating a chapter keeps the reader's own comments and the ones they liked. */
    @Query("DELETE FROM comment WHERE fileHash = :fileHash AND section = :section AND authorId != ${CommentEntity.ME} AND liked = 0")
    suspend fun deleteGenerated(fileHash: String, section: Int)

    @Query("UPDATE comment SET liked = :liked, likes = MAX(0, likes + CASE WHEN :liked THEN 1 ELSE -1 END) WHERE id = :id AND liked != :liked")
    suspend fun setLiked(id: String, liked: Boolean)

    @Query("UPDATE comment SET hidden = 1 WHERE id = :id")
    suspend fun hide(id: String)

    @Query("DELETE FROM comment WHERE fileHash = :fileHash AND authorId != ${CommentEntity.ME}")
    suspend fun deleteAllGenerated(fileHash: String)

    @Query("DELETE FROM chapter_state WHERE fileHash = :fileHash")
    suspend fun deleteChapters(fileHash: String)

    @Query("DELETE FROM book_memory WHERE fileHash = :fileHash")
    suspend fun deleteMemory(fileHash: String)

    @Query("SELECT * FROM budget_ledger WHERE day = :day")
    suspend fun ledger(day: Long): LedgerEntity?

    @Query("SELECT * FROM budget_ledger WHERE day = :day")
    fun observeLedger(day: Long): Flow<LedgerEntity?>

    @Query("SELECT * FROM budget_ledger WHERE day > :sinceDay ORDER BY day")
    suspend fun ledgerSince(sinceDay: Long): List<LedgerEntity>

    @Upsert
    suspend fun upsertLedger(entry: LedgerEntity)

    @Transaction
    suspend fun charge(day: Long, comments: Int, input: Long, cached: Long, output: Long) {
        val old = ledger(day) ?: LedgerEntity(day, 0, 0, 0, 0)
        upsertLedger(
            old.copy(
                comments = old.comments + comments,
                inputTokens = old.inputTokens + input,
                cachedTokens = old.cachedTokens + cached,
                outputTokens = old.outputTokens + output,
            ),
        )
    }

    /** Clears generated content of a book but keeps the reader's comments and the switch. */
    @Transaction
    suspend fun resetBook(fileHash: String) {
        deleteAllGenerated(fileHash)
        deleteChapters(fileHash)
        deleteMemory(fileHash)
        deleteCast(fileHash)
    }
}

/**
 * `ai_comments.db`. Holds user data (the reader's comments, likes, per-book switches) next to
 * caches, so schema changes need real migrations, never a destructive fallback (§10).
 */
@Database(
    entities = [
        BookCommentsEntity::class,
        CastEntity::class,
        BookMemoryEntity::class,
        ChapterStateEntity::class,
        CommentEntity::class,
        LedgerEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class CommentsDatabase : RoomDatabase() {
    abstract fun dao(): CommentsDao

    companion object {
        const val FILE_NAME = "ai_comments.db"
    }
}

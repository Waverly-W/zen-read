package com.zenread.data.ai.comments

import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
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
    /** This exact row is in the sync folder (downloaded from it or uploaded to it). */
    @ColumnInfo(defaultValue = "0") val remote: Boolean = false,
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
    /** This exact row is in the sync folder (downloaded from it or uploaded to it). */
    @ColumnInfo(defaultValue = "0") val remote: Boolean = false,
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
    /** When [liked] or [hidden] last changed (the sync clock); 0 for never. */
    @ColumnInfo(defaultValue = "0") val markedAt: Long = 0,
) {
    companion object {
        const val ME = -1
    }
}

/**
 * A like or hide that came from another device before the comment it belongs to (the log is
 * read before the generated chapters are downloaded). Applied when the comment arrives.
 */
@Entity(tableName = "comment_pending_mark")
data class PendingMarkEntity(
    @PrimaryKey val id: String,
    val fileHash: String,
    val liked: Boolean,
    val hidden: Boolean,
    val markedAt: Long,
)

/**
 * The reader's own persona, or their version of a built-in one (§6.5). User data. A deleted
 * row (a removed persona of their own, a built-in one restored) stays as a tombstone for sync.
 */
@Entity(tableName = "persona")
data class PersonaEntity(
    @PrimaryKey val id: Int,
    /** [PersonaCatalog.ZH] or [PersonaCatalog.EN]: the pool it joins. */
    val language: String,
    /** The persona in the entry format of `assets/personas` ([PersonaPool.encode]). */
    val data: String,
    val custom: Boolean,
    val enabled: Boolean = true,
    val pinned: Boolean = false,
    val deleted: Boolean = false,
    /** Sync clock. */
    val updatedAt: Long,
)

/** The version ([versionTag][com.zenread.data.sync.engine.versionTag]) of a sync-folder file last seen. */
@Entity(tableName = "comment_sync_file", primaryKeys = ["fileHash", "name"])
data class SyncFileEntity(
    val fileHash: String,
    val name: String,
    val remoteTag: String,
)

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

    @Query(
        "UPDATE comment SET liked = :liked, likes = MAX(0, likes + CASE WHEN :liked THEN 1 ELSE -1 END), markedAt = :at " +
            "WHERE id = :id AND liked != :liked",
    )
    suspend fun setLiked(id: String, liked: Boolean, at: Long = System.currentTimeMillis())

    @Query("UPDATE comment SET hidden = 1, markedAt = :at WHERE id = :id AND hidden = 0")
    suspend fun hide(id: String, at: Long = System.currentTimeMillis())

    // --- Sync (CommentsSync) ---

    @Query("SELECT * FROM book_ai_comments")
    suspend fun books(): List<BookCommentsEntity>

    @Query("SELECT * FROM comment WHERE markedAt > 0")
    suspend fun markedComments(): List<CommentEntity>

    @Query("SELECT * FROM comment WHERE id = :id")
    suspend fun comment(id: String): CommentEntity?

    @Query("SELECT * FROM comment WHERE fileHash = :fileHash AND section BETWEEN :from AND :to AND authorId != ${CommentEntity.ME}")
    suspend fun generatedComments(fileHash: String, from: Int, to: Int): List<CommentEntity>

    @Query("SELECT * FROM comment WHERE fileHash = :fileHash AND section = :section AND authorId != ${CommentEntity.ME}")
    suspend fun generatedComments(fileHash: String, section: Int): List<CommentEntity>

    /** What a regeneration would keep: the reader's own comments and the ones they liked. */
    @Query("SELECT * FROM comment WHERE fileHash = :fileHash AND (authorId = ${CommentEntity.ME} OR liked = 1)")
    suspend fun keptComments(fileHash: String): List<CommentEntity>

    @Query("DELETE FROM comment WHERE id IN (:ids)")
    suspend fun deleteComments(ids: List<String>)

    @Query("UPDATE comment SET liked = :liked, hidden = :hidden, likes = :likes, markedAt = :markedAt WHERE id = :id")
    suspend fun mark(id: String, liked: Boolean, hidden: Boolean, likes: Int, markedAt: Long)

    @Query("SELECT * FROM comment_pending_mark")
    suspend fun pendingMarks(): List<PendingMarkEntity>

    @Query("SELECT * FROM comment_pending_mark WHERE id = :id")
    suspend fun pendingMark(id: String): PendingMarkEntity?

    @Upsert
    suspend fun upsertPendingMark(mark: PendingMarkEntity)

    @Query("DELETE FROM comment_pending_mark WHERE id = :id")
    suspend fun deletePendingMark(id: String)

    @Query("SELECT * FROM comment_sync_file WHERE fileHash = :fileHash")
    suspend fun syncFiles(fileHash: String): List<SyncFileEntity>

    @Upsert
    suspend fun upsertSyncFile(file: SyncFileEntity)

    @Query("DELETE FROM comment_sync_file WHERE fileHash = :fileHash AND name = :name")
    suspend fun deleteSyncFile(fileHash: String, name: String)

    @Query("DELETE FROM comment_sync_file WHERE fileHash = :fileHash")
    suspend fun deleteSyncFiles(fileHash: String)

    @Query("UPDATE chapter_state SET remote = 1 WHERE fileHash = :fileHash AND section = :section AND version = :version AND updatedAt = :updatedAt")
    suspend fun markChapterRemote(fileHash: String, section: Int, version: Int, updatedAt: Long)

    @Query("UPDATE book_memory SET remote = 1 WHERE fileHash = :fileHash AND updatedAt = :updatedAt")
    suspend fun markMemoryRemote(fileHash: String, updatedAt: Long)

    @Query("DELETE FROM chapter_state WHERE fileHash = :fileHash AND section = :section")
    suspend fun deleteChapter(fileHash: String, section: Int)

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

    @Query("SELECT * FROM persona")
    fun observePersonas(): Flow<List<PersonaEntity>>

    @Query("SELECT * FROM persona")
    suspend fun personas(): List<PersonaEntity>

    @Query("SELECT * FROM persona WHERE id = :id")
    suspend fun persona(id: Int): PersonaEntity?

    @Upsert
    suspend fun upsertPersona(persona: PersonaEntity)

    /** Clears generated content of a book but keeps the reader's comments and the switch. */
    @Transaction
    suspend fun resetBook(fileHash: String) {
        deleteAllGenerated(fileHash)
        deleteChapters(fileHash)
        deleteMemory(fileHash)
        deleteCast(fileHash)
        // Read the sync folder's files again: they are of the old circle and get replaced.
        deleteSyncFiles(fileHash)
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
        PendingMarkEntity::class,
        SyncFileEntity::class,
        PersonaEntity::class,
    ],
    version = 3,
    exportSchema = true,
    autoMigrations = [
        // 0.11: sync (clock for likes and hides, what is in the sync folder).
        AutoMigration(from = 1, to = 2, spec = CommentsDatabase.Marks::class),
        // 0.12: the reader's personas.
        AutoMigration(from = 2, to = 3),
    ],
)
abstract class CommentsDatabase : RoomDatabase() {
    abstract fun dao(): CommentsDao

    /** Likes and hides made before 0.11 get a clock, so they sync too. */
    class Marks : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) {
            connection.execSQL("UPDATE comment SET markedAt = MAX(createdAt, 1) WHERE liked = 1 OR hidden = 1")
        }
    }

    companion object {
        const val FILE_NAME = "ai_comments.db"
    }
}

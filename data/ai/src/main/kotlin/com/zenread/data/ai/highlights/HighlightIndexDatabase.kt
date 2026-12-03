package com.zenread.data.ai.highlights

import android.util.Log
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomDatabase
import androidx.room.RoomRawQuery
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import kotlinx.coroutines.flow.Flow

/**
 * A highlight copied from the library for the highlight chat. A cache: the library's
 * annotations stay the source of truth and [HighlightIndex.sync] rewrites what changed.
 */
@Entity(tableName = "highlights", indices = [Index("bookId"), Index("createdAt")])
data class HighlightEntity(
    /** The library annotation id; also the FTS5 rowid. */
    @PrimaryKey val annotationId: Long,
    val bookId: Long,
    val bookTitle: String,
    val bookAuthor: String,
    val chapter: String,
    val cfi: String,
    val text: String,
    val note: String?,
    val color: String,
    /** [TagCodec.encode]d tags. */
    val tags: String,
    val position: Float,
    val createdAt: Long,
    /** [HighlightDoc.body]: what is searched and embedded. */
    val body: String,
    /** [HighlightDoc.signature]. */
    val signature: String,
    /** [HighlightDoc.contentHash]; a change drops the vector. */
    val contentHash: String,
    /** Little-endian float32 ([com.zenread.data.ai.rag.VectorMath.encode]); null until embedded. */
    val vector: ByteArray?,
    /** `providerId/model` that produced [vector]. */
    val vectorModel: String?,
)

data class HighlightSignatureRow(val annotationId: Long, val signature: String)

/** Everything but the vector. */
data class HighlightRow(
    val annotationId: Long,
    val bookId: Long,
    val bookTitle: String,
    val bookAuthor: String,
    val chapter: String,
    val cfi: String,
    val text: String,
    val note: String?,
    val color: String,
    val tags: String,
    val position: Float,
    val createdAt: Long,
)

data class HighlightVectorRow(
    val annotationId: Long,
    val bookId: Long,
    val color: String,
    val tags: String,
    val contentHash: String,
    val vector: ByteArray,
)

data class HighlightBodyRow(val annotationId: Long, val body: String, val contentHash: String)

data class HighlightFtsHit(val id: Long, val score: Double)

@Dao
interface HighlightDao {
    @Query("SELECT annotationId, signature FROM highlights")
    suspend fun signatures(): List<HighlightSignatureRow>

    @Query("SELECT COUNT(*) FROM highlights")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM highlights WHERE vectorModel = :model AND vector IS NOT NULL")
    fun observeEmbedded(model: String): Flow<Int>

    @Query(
        "SELECT annotationId, bookId, bookTitle, bookAuthor, chapter, cfi, text, note, color, tags, position, createdAt " +
            "FROM highlights WHERE annotationId IN (:ids)",
    )
    suspend fun rows(ids: List<Long>): List<HighlightRow>

    @Query("SELECT annotationId, body, contentHash FROM highlights WHERE vector IS NULL OR vectorModel IS NULL OR vectorModel != :model ORDER BY createdAt DESC LIMIT :limit")
    suspend fun pendingVectors(model: String, limit: Int): List<HighlightBodyRow>

    @Query("SELECT annotationId, bookId, color, tags, contentHash, vector FROM highlights WHERE vectorModel = :model AND vector IS NOT NULL")
    suspend fun vectors(model: String): List<HighlightVectorRow>

    @Query(
        "SELECT annotationId, bookId, color, tags, contentHash, vector FROM highlights " +
            "WHERE vectorModel = :model AND vector IS NOT NULL AND annotationId IN (:ids)",
    )
    suspend fun vectors(model: String, ids: List<Long>): List<HighlightVectorRow>

    /** Filtered rows (see [HighlightSql]). */
    @RawQuery
    suspend fun query(query: RoomRawQuery): List<HighlightRow>

    @RawQuery
    suspend fun ftsSearch(query: RoomRawQuery): List<HighlightFtsHit>

    @RawQuery
    suspend fun count(query: RoomRawQuery): Int
}

/**
 * `highlight_index.db`: kept apart from `ai_index.db` so neither schema change wipes the other
 * (both are caches rebuilt destructively). Uses the bundled SQLite for FTS5, like the book index.
 */
@Database(entities = [HighlightEntity::class], version = 1, exportSchema = true)
abstract class HighlightIndexDatabase : RoomDatabase() {
    abstract fun highlights(): HighlightDao

    /** Creates the FTS5 table Room cannot declare. */
    object FtsCallback : Callback() {
        @Volatile
        var ftsAvailable: Boolean = false
            private set

        override fun onOpen(connection: SQLiteConnection) {
            ftsAvailable = try {
                connection.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS $FTS_TABLE USING fts5(terms, tokenize = 'unicode61 remove_diacritics 2')",
                )
                true
            } catch (e: Exception) {
                Log.w("ZenHighlightIndex", "FTS5 unavailable, keyword search falls back to in-memory BM25", e)
                false
            }
        }
    }

    companion object {
        const val FTS_TABLE = "highlight_fts"
        const val FILE_NAME = "highlight_index.db"
    }
}

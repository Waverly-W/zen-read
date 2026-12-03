package com.zenread.data.ai.highlights

import android.util.Log
import androidx.room.RoomRawQuery
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteStatement
import com.zenread.core.common.ApplicationScope
import com.zenread.data.ai.ChatClient
import com.zenread.data.ai.chat.ChatException
import com.zenread.data.ai.chat.ModelRef
import com.zenread.data.ai.highlights.HighlightIndexDatabase.Companion.FTS_TABLE
import com.zenread.data.ai.rag.Bm25
import com.zenread.data.ai.rag.HybridRanker
import com.zenread.data.ai.rag.Scored
import com.zenread.data.ai.rag.TextTokenizer
import com.zenread.data.ai.rag.VectorMath
import com.zenread.data.ai.settings.AiSettingsRepository
import java.util.TreeMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keyword (FTS5) and, when an embedding model is configured, vector index over the reader's
 * highlights and notes, in `highlight_index.db`. Kept current incrementally: [sync] compares
 * signatures and rewrites only added, changed and removed highlights; only rows whose text
 * changed lose their vector, and only rows without a vector are embedded.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class HighlightIndex @Inject constructor(
    private val db: HighlightIndexDatabase,
    private val settings: AiSettingsRepository,
    private val chat: ChatClient,
    @param:ApplicationScope private val appScope: CoroutineScope,
) {
    private val dao: HighlightDao get() = db.highlights()
    private val writeLock = Mutex()
    private val embedLock = Mutex()
    private val embedding = MutableStateFlow(EmbedProgress())
    private var embedJob: Job? = null

    /**
     * Decoded, normalized vectors of one model, loaded on the first vector query. Writes patch
     * it in place (under [cacheLock], after their transaction) instead of forcing a reload.
     */
    private val cacheLock = Mutex()
    private var cache: VectorCache? = null

    private val ftsAvailable: Boolean get() = HighlightIndexDatabase.FtsCallback.ftsAvailable

    val state: Flow<HighlightIndexState> = settings.settings
        .map { it.resolvedEmbeddingModel?.let(::modelKey) }
        .distinctUntilChanged()
        .flatMapLatest { key ->
            combine(
                dao.observeCount(),
                if (key == null) flowOf(0) else dao.observeEmbedded(key),
                embedding,
            ) { total, embedded, progress ->
                HighlightIndexState(
                    total = total,
                    embedded = embedded,
                    embeddingConfigured = key != null,
                    embedding = progress.running,
                    error = progress.error?.takeIf { progress.model == key },
                )
            }
        }

    /**
     * Makes the index hold exactly [docs] (the caller has already left out private books).
     * Cheap when nothing changed: one signature scan. Starts embedding new rows afterwards.
     */
    suspend fun sync(docs: List<HighlightDoc>) {
        // Signatures hash every document: keep that off the caller's (often the main) thread.
        withContext(Dispatchers.Default) {
            writeLock.withLock {
                val existing = dao.signatures().associate { it.annotationId to it.signature }
                val diff = IndexDiff.of(existing, docs)
                if (!diff.isEmpty) write(diff)
            }
        }
        scheduleEmbedding(retry = false)
    }

    /**
     * Drops the decoded vectors kept for vector search (a few KB per highlight); the next
     * query loads them again. Call when no chat needs them any more.
     */
    fun releaseVectorCache() {
        appScope.launch { cacheLock.withLock { cache = null } }
    }

    /** Stops computing vectors; keyword search keeps working. */
    fun cancelEmbedding() {
        embedJob?.cancel()
    }

    /**
     * Embeds rows that have no vector from the current model. After a failure only an explicit
     * [retry] (or another model) tries again, so a broken key does not hit the API on every sync.
     */
    fun scheduleEmbedding(retry: Boolean = true) {
        if (embedJob?.isActive == true) return
        embedJob = appScope.launch(Dispatchers.IO) { embedPending(retry) }
    }

    /**
     * Highlights for [question] within [filter]: all of them when the pool is small, else the
     * best keyword/vector hits, else the most recent ones.
     */
    suspend fun search(
        question: String,
        filter: HighlightFilter = HighlightFilter.NONE,
        limit: Int = HighlightPrompt.SEARCH_LIMIT,
    ): HighlightRetrieval = withContext(Dispatchers.Default) { searchOnDefault(question, filter, limit) }

    private suspend fun searchOnDefault(question: String, filter: HighlightFilter, limit: Int): HighlightRetrieval {
        val clause = HighlightSql.filterClause(filter)
        val pool = dao.count(raw("SELECT COUNT(*) FROM highlights h WHERE 1${clause.sql}", clause.args))
        if (pool == 0) return HighlightRetrieval(RetrievalMode.ALL, emptyList(), 0)

        if (pool <= HighlightPrompt.ALL_MAX_COUNT) {
            val rows = dao.query(raw("SELECT ${ROW_COLUMNS} FROM highlights h WHERE 1${clause.sql}", clause.args))
            val hits = rows.map { it.toHit() }
            if (HighlightSelection.fitsWhole(hits, HighlightPrompt.ALL_MAX_COUNT, HighlightPrompt.ALL_MAX_CHARS)) {
                val positions = rows.associate { it.annotationId to it.position }
                return HighlightRetrieval(RetrievalMode.ALL, HighlightSelection.bookOrder(hits, positions), pool)
            }
        }

        val candidates = limit * 2
        val lexical = try {
            keywordSearch(HighlightQuery.keywords(question), clause, candidates)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Keyword search failed: ${e.javaClass.simpleName}")
            emptyList()
        }
        val vector = vectorSearch(question, filter, candidates)
        val ranked = if (vector.isEmpty()) lexical.take(limit) else HybridRanker.merge(lexical, vector, limit)
        if (ranked.isEmpty()) {
            val recent = dao.query(
                raw("SELECT $ROW_COLUMNS FROM highlights h WHERE 1${clause.sql} ORDER BY h.createdAt DESC LIMIT ?", clause.args + limit.toLong()),
            )
            return HighlightRetrieval(RetrievalMode.RECENT, recent.map { it.toHit() }, pool)
        }
        val rows = dao.rows(ranked.map { it.id }).associateBy { it.annotationId }
        val hits = ranked.mapNotNull { scored -> rows[scored.id]?.toHit(scored.score) }
        return HighlightRetrieval(RetrievalMode.SEARCH, hits, pool)
    }

    private suspend fun keywordSearch(keywords: String, clause: SqlClause, limit: Int): List<Scored> {
        if (ftsAvailable) {
            val match = TextTokenizer.ftsQuery(keywords) ?: return emptyList()
            val sql = "SELECT $FTS_TABLE.rowid AS id, bm25($FTS_TABLE) AS score FROM $FTS_TABLE " +
                "JOIN highlights h ON h.annotationId = $FTS_TABLE.rowid " +
                "WHERE $FTS_TABLE MATCH ?${clause.sql} ORDER BY score LIMIT ?"
            val hits = dao.ftsSearch(raw(sql, listOf<Any>(match) + clause.args + limit.toLong()))
            // FTS5 bm25() is lower-is-better.
            return hits.map { Scored(it.id, -it.score) }.filter { it.score > 0 }
        }
        val rows = dao.query(raw("SELECT $ROW_COLUMNS FROM highlights h WHERE 1${clause.sql}", clause.args))
        return Bm25(rows.map { it.annotationId to it.searchText() }).search(keywords, limit)
    }

    private suspend fun vectorSearch(question: String, filter: HighlightFilter, limit: Int): List<Scored> {
        val ref = settings.current().resolvedEmbeddingModel ?: return emptyList()
        val key = modelKey(ref)
        return try {
            val vectors = vectorsFor(key, filter)
            if (vectors.isEmpty()) return emptyList()
            val query = withTimeoutOrNull(QUERY_TIMEOUT_MS) { chat.embed(listOf(question.take(4096)), ref).single() }
                ?: return emptyList()
            VectorMath.topKOfNormalized(query, vectors, limit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Vector query unavailable, using keywords: ${e.javaClass.simpleName}")
            emptyList()
        }
    }

    /** `(id, unit vector)` of [model] within [filter], in annotation-id order. */
    private suspend fun vectorsFor(model: String, filter: HighlightFilter): List<Pair<Long, FloatArray>> = cacheLock.withLock {
        val current = cache?.takeIf { it.model == model } ?: VectorCache(model).also { loaded ->
            dao.vectors(model).forEach { loaded.put(it.toCached()) }
            cache = loaded
        }
        if (filter.isEmpty) current.all() else current.matching(filter)
    }

    /** Applies [block] to the loaded cache, if any; holders of [writeLock] call it after committing. */
    private suspend inline fun patchCache(block: (VectorCache) -> Unit) {
        cacheLock.withLock { cache?.let(block) }
    }

    private suspend fun embedPending(retry: Boolean) = embedLock.withLock {
        val ref = settings.current().resolvedEmbeddingModel ?: return@withLock
        val key = modelKey(ref)
        val last = embedding.value
        if (!retry && last.error != null && last.model == key) return@withLock
        embedding.value = EmbedProgress(running = true, model = key)
        var error: String? = null
        try {
            while (true) {
                val batch = dao.pendingVectors(key, EMBED_BATCH)
                if (batch.isEmpty()) break
                val vectors = chat.embed(batch.map { it.body.take(EMBED_CHARS) }, ref)
                if (vectors.size != batch.size) throw ChatException(ChatException.Kind.PROTOCOL, "Embedding count mismatch")
                saveVectors(batch.zip(vectors), key)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ChatException) {
            error = e.message
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            embedding.update { EmbedProgress(running = false, model = key, error = error) }
        }
    }

    private suspend fun saveVectors(vectors: List<Pair<HighlightBodyRow, FloatArray>>, model: String) {
        writeLock.withLock {
            db.useWriterConnection { transactor ->
                transactor.immediateTransaction {
                    // The content hash guards against a sync that changed the text meanwhile.
                    usePrepared("UPDATE highlights SET vector = ?, vectorModel = ? WHERE annotationId = ? AND contentHash = ?") { statement ->
                        vectors.forEach { (row, vector) ->
                            statement.bindBlob(1, VectorMath.encode(vector))
                            statement.bindText(2, model)
                            statement.bindLong(3, row.annotationId)
                            statement.bindText(4, row.contentHash)
                            statement.step()
                            statement.reset()
                        }
                    }
                }
            }
            // Only rows whose hash still matched got the vector: read back what was stored.
            patchCache { current ->
                if (current.model == model) dao.vectors(model, vectors.map { it.first.annotationId }).forEach { current.put(it.toCached()) }
            }
        }
    }

    private suspend fun write(diff: IndexDiff) {
        db.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                if (diff.deletes.isNotEmpty()) {
                    usePrepared("DELETE FROM highlights WHERE annotationId = ?") { statement ->
                        diff.deletes.forEach { statement.bindLong(1, it); statement.step(); statement.reset() }
                    }
                    if (ftsAvailable) {
                        usePrepared("DELETE FROM $FTS_TABLE WHERE rowid = ?") { statement ->
                            diff.deletes.forEach { statement.bindLong(1, it); statement.step(); statement.reset() }
                        }
                    }
                }
                if (diff.upserts.isNotEmpty()) {
                    usePrepared(UPSERT_SQL) { statement ->
                        diff.upserts.forEach { doc ->
                            bindDoc(statement, doc)
                            statement.step()
                            statement.reset()
                        }
                    }
                    if (ftsAvailable) {
                        usePrepared("DELETE FROM $FTS_TABLE WHERE rowid = ?") { statement ->
                            diff.upserts.forEach { statement.bindLong(1, it.annotationId); statement.step(); statement.reset() }
                        }
                        usePrepared("INSERT INTO $FTS_TABLE (rowid, terms) VALUES (?, ?)") { statement ->
                            diff.upserts.forEach { doc ->
                                statement.bindLong(1, doc.annotationId)
                                statement.bindText(2, TextTokenizer.indexTerms(doc.bookTitle + "\n" + doc.chapter + "\n" + doc.body))
                                statement.step()
                                statement.reset()
                            }
                        }
                    }
                }
            }
        }
        // Mirror the upsert in the cached vectors: a changed text drops the vector, anything
        // else only updates what filters read. New rows have no vector yet.
        patchCache { current ->
            diff.deletes.forEach(current::remove)
            diff.upserts.forEach { doc ->
                val cached = current[doc.annotationId] ?: return@forEach
                if (cached.contentHash != doc.contentHash) {
                    current.remove(doc.annotationId)
                } else {
                    current.put(CachedVector(cached.id, doc.bookId, doc.color, TagCodec.decode(TagCodec.encode(doc.tags)), cached.contentHash, cached.vector))
                }
            }
        }
    }

    private fun bindDoc(statement: SQLiteStatement, doc: HighlightDoc) {
        statement.bindLong(1, doc.annotationId)
        statement.bindLong(2, doc.bookId)
        statement.bindText(3, doc.bookTitle)
        statement.bindText(4, doc.bookAuthor)
        statement.bindText(5, doc.chapter)
        statement.bindText(6, doc.cfi)
        statement.bindText(7, doc.text)
        val note = doc.note?.takeIf { it.isNotBlank() }
        if (note == null) statement.bindNull(8) else statement.bindText(8, note)
        statement.bindText(9, doc.color)
        statement.bindText(10, TagCodec.encode(doc.tags))
        statement.bindDouble(11, doc.position.toDouble())
        statement.bindLong(12, doc.createdAt)
        statement.bindText(13, doc.body)
        statement.bindText(14, doc.signature)
        statement.bindText(15, doc.contentHash)
    }

    private data class EmbedProgress(val running: Boolean = false, val model: String? = null, val error: String? = null)

    private class CachedVector(
        val id: Long,
        val bookId: Long,
        val color: String,
        val tags: List<String>,
        val contentHash: String,
        /** Unit length. */
        val vector: FloatArray,
    )

    /** Vectors by annotation id (the order a table scan returns them, so ties rank as before). */
    private class VectorCache(val model: String) {
        private val entries = TreeMap<Long, CachedVector>()

        /** Built once per change of the vector set, not once per query. */
        private var pairs: List<Pair<Long, FloatArray>>? = null

        operator fun get(id: Long): CachedVector? = entries[id]

        fun put(vector: CachedVector) {
            val previous = entries.put(vector.id, vector)
            if (previous == null || previous.vector !== vector.vector) pairs = null
        }

        fun remove(id: Long) {
            if (entries.remove(id) != null) pairs = null
        }

        fun all(): List<Pair<Long, FloatArray>> = pairs ?: entries.values.map { it.id to it.vector }.also { pairs = it }

        fun matching(filter: HighlightFilter): List<Pair<Long, FloatArray>> =
            entries.values.filter { filter.matches(it.bookId, it.color, it.tags) }.map { it.id to it.vector }
    }

    private companion object {
        const val TAG = "ZenHighlightIndex"
        const val QUERY_TIMEOUT_MS = 15_000L
        const val EMBED_BATCH = 32
        const val EMBED_CHARS = 2_000

        const val ROW_COLUMNS =
            "h.annotationId, h.bookId, h.bookTitle, h.bookAuthor, h.chapter, h.cfi, h.text, h.note, h.color, h.tags, h.position, h.createdAt"

        /** On update, the vector survives only when the embedded text is unchanged. */
        const val UPSERT_SQL =
            "INSERT INTO highlights (annotationId, bookId, bookTitle, bookAuthor, chapter, cfi, text, note, color, tags, position, " +
                "createdAt, body, signature, contentHash, vector, vectorModel) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL) " +
                "ON CONFLICT(annotationId) DO UPDATE SET bookId = excluded.bookId, bookTitle = excluded.bookTitle, " +
                "bookAuthor = excluded.bookAuthor, chapter = excluded.chapter, cfi = excluded.cfi, text = excluded.text, " +
                "note = excluded.note, color = excluded.color, tags = excluded.tags, position = excluded.position, " +
                "createdAt = excluded.createdAt, body = excluded.body, signature = excluded.signature, " +
                "vector = CASE WHEN highlights.contentHash = excluded.contentHash THEN highlights.vector ELSE NULL END, " +
                "vectorModel = CASE WHEN highlights.contentHash = excluded.contentHash THEN highlights.vectorModel ELSE NULL END, " +
                "contentHash = excluded.contentHash"

        fun HighlightVectorRow.toCached() = CachedVector(
            annotationId,
            bookId,
            color,
            TagCodec.decode(tags),
            contentHash,
            VectorMath.normalized(VectorMath.decode(vector)),
        )

        fun modelKey(ref: ModelRef): String = "${ref.providerId}/${ref.model}"

        fun raw(sql: String, args: List<Any>) = RoomRawQuery(sql) { statement ->
            args.forEachIndexed { i, arg ->
                when (arg) {
                    is Long -> statement.bindLong(i + 1, arg)
                    is Int -> statement.bindLong(i + 1, arg.toLong())
                    else -> statement.bindText(i + 1, arg.toString())
                }
            }
        }

        fun HighlightRow.searchText(): String = listOfNotNull(text, note, TagCodec.decode(tags).joinToString(" ")).joinToString("\n")

        fun HighlightRow.toHit(score: Double = 0.0) = HighlightHit(
            annotationId = annotationId,
            bookId = bookId,
            bookTitle = bookTitle,
            bookAuthor = bookAuthor,
            chapter = chapter,
            cfi = cfi,
            text = text,
            note = note,
            color = color,
            createdAt = createdAt,
            score = score,
            tags = TagCodec.decode(tags),
        )
    }
}

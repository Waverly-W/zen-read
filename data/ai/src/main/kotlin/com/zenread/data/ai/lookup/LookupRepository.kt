package com.zenread.data.ai.lookup

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import com.zenread.core.common.BookMove
import com.zenread.data.ai.rag.BookRetriever
import com.zenread.data.ai.rag.IndexStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Saved glossaries per book (see [GlossaryCache] for which one is shown). */
@Singleton
class GlossaryRepository @Inject constructor(private val db: LookupDatabase) {
    private val dao get() = db.glossaries()

    suspend fun saved(bookId: Long, language: String): List<SavedGlossary> =
        dao.forBook(bookId).filter { it.language == language }.map { it.toModel() }

    /** [saved], again after every change (for the name highlight rule, docs/highlight-rules.md). */
    fun observe(bookId: Long, language: String): Flow<List<SavedGlossary>> =
        dao.observeForBook(bookId).map { all -> all.filter { it.language == language }.map { it.toModel() } }

    /** The book got a new file: how far each glossary goes is the same place in it. */
    internal suspend fun moveBook(move: BookMove) = db.withTransaction {
        for (glossary in dao.forBook(move.bookId)) {
            val boundary = move.mapLocation(glossary.boundaryCfi)
            if (boundary == glossary.boundaryCfi) continue
            dao.delete(glossary.bookId, glossary.boundaryCfi)
            if (boundary != null) dao.upsert(glossary.copy(boundaryCfi = boundary))
        }
    }

    suspend fun save(bookId: Long, boundaryCfi: String, fraction: Float, language: String, entries: List<GlossaryEntry>) = db.withTransaction {
        dao.upsert(
            GlossaryEntity(
                bookId = bookId,
                boundaryCfi = boundaryCfi,
                fraction = fraction,
                language = language,
                entries = JSON.encodeToString(entries.map { StoredEntry(it.name, it.kind.name, it.note) }),
                createdAt = System.currentTimeMillis(),
            ),
        )
        val all = dao.forBook(bookId).map { it.toModel() }
        GlossaryCache.toPrune(all).forEach { dao.delete(bookId, it.boundaryCfi) }
    }

    private fun GlossaryEntity.toModel() = SavedGlossary(
        bookId = bookId,
        boundaryCfi = boundaryCfi,
        fraction = fraction,
        entries = runCatching { JSON.decodeFromString<List<StoredEntry>>(entries) }.getOrDefault(emptyList()).map {
            GlossaryEntry(it.name, GlossaryKind.entries.firstOrNull { k -> k.name == it.kind } ?: GlossaryKind.OTHER, it.note)
        },
        createdAt = createdAt,
    )

    @Serializable
    private data class StoredEntry(val name: String, val kind: String, val note: String)

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}

/**
 * Index passages for a lookup, limited to text that ends before the reader's position. Empty
 * when the book has no index; callers then rely on the in-page scan alone.
 */
@Singleton
class SpoilerFreeRetriever @Inject constructor(
    private val retriever: BookRetriever,
    private val store: IndexStore,
) {
    suspend fun search(bookId: Long, query: String, boundaryCfi: String, limit: Int): List<String> {
        // Over-fetch: most hits may lie after the position and get dropped.
        val hits = retriever.search(bookId, query, limit * CANDIDATE_FACTOR)
        if (hits.isEmpty()) return emptyList()
        val next = store.dao.chunks(hits.map { it.chunkId + 1 }).associate { it.id to it.cfi }
        return SpoilerGuard.chunksBefore(hits, boundaryCfi) { next[it.chunkId + 1] }
            .take(limit)
            .map { it.text }
    }

    private companion object {
        const val CANDIDATE_FACTOR = 5
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal object LookupModule {
    @Provides
    @Singleton
    fun lookupDatabase(@ApplicationContext context: Context): LookupDatabase =
        Room.databaseBuilder(context, LookupDatabase::class.java, "ai_lookup.db")
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
}

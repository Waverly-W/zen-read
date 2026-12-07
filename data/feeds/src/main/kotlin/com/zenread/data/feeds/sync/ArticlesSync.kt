package com.zenread.data.feeds.sync

import androidx.room.withTransaction
import com.zenread.core.database.ArticleEntity
import com.zenread.core.database.SyncTombstoneEntity
import com.zenread.core.database.ZenReadDatabase
import com.zenread.data.sync.engine.ApplyResult
import com.zenread.data.sync.engine.RecordKind
import com.zenread.data.sync.engine.SyncExtension
import com.zenread.data.sync.engine.SyncFolder
import com.zenread.data.sync.engine.SyncMerge
import com.zenread.data.sync.engine.SyncRecord
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A book as [ArticlesSync] needs to know it. */
internal data class SyncedBook(val id: Long, val hash: String, val updatedAt: Long, val files: List<File>)

/** The part of the main database [ArticlesSync] reads and writes; faked in unit tests. */
internal interface ArticleSyncStore {
    suspend fun <T> transaction(block: suspend () -> T): T

    /** Every article with its book. */
    suspend fun articles(): List<Pair<SyncedBook, ArticleEntity>>

    suspend fun bookByHash(hash: String): SyncedBook?

    suspend fun book(id: Long): SyncedBook?

    suspend fun articleOf(bookId: Long): ArticleEntity?

    suspend fun articleByUrl(url: String): ArticleEntity?

    suspend fun upsert(article: ArticleEntity)

    /** Deletes the book (its article and annotations cascade) and records its tombstone at [at]. */
    suspend fun deleteBook(book: SyncedBook, at: Long)
}

internal class RoomArticleSyncStore(private val db: ZenReadDatabase) : ArticleSyncStore {
    override suspend fun <T> transaction(block: suspend () -> T): T = db.withTransaction { block() }

    override suspend fun articles(): List<Pair<SyncedBook, ArticleEntity>> {
        val books = db.syncDao().books().associateBy { it.id }
        return db.articleDao().all().mapNotNull { article -> books[article.bookId]?.let { it.toSynced() to article } }
    }

    override suspend fun bookByHash(hash: String) = db.bookDao().findByHash(hash)?.toSynced()

    override suspend fun book(id: Long) = db.bookDao().get(id)?.toSynced()

    override suspend fun articleOf(bookId: Long) = db.articleDao().get(bookId)

    override suspend fun articleByUrl(url: String) = db.articleDao().findByUrl(url)

    override suspend fun upsert(article: ArticleEntity) = db.articleDao().upsert(article)

    override suspend fun deleteBook(book: SyncedBook, at: Long) {
        db.bookDao().insertTombstone(SyncTombstoneEntity(SyncTombstoneEntity.KIND_BOOK, book.hash, at))
        db.bookDao().deleteRow(book.id)
    }

    private fun com.zenread.core.database.BookEntity.toSynced() =
        SyncedBook(id, fileHash, updatedAt, listOfNotNull(File(filePath), coverPath?.let(::File)))
}

/** All rows; [ArticleDao][com.zenread.core.database.ArticleDao] only has the Flow form. */
private suspend fun com.zenread.core.database.ArticleDao.all(): List<ArticleEntity> = observeAll().first()

/**
 * Syncs the `articles` table (docs/feeds.md §11): record kind [KIND], id = the book's file
 * SHA-256, data = `{url, siteName, feedUrl, publishedAt, savedAt}`, clock = `updated_at`.
 *
 * - The book itself travels as an ordinary `book` record, applied before extension records, so
 *   a remote article normally finds its (possibly not yet downloaded) book. When this device does
 *   not have the book (yet, or any more), the record is not applied and stays in the cloud, like
 *   annotations of a missing book in `RoomSyncLocalStore`.
 * - Deleting the book removes its article row by cascade; the book's tombstone carries the
 *   deletion, so article records are never tombstoned.
 * - Two books with the same URL (the same page saved on two devices, docs/feeds.md §6.3): the
 *   one saved earlier stays (then the smaller hash); the other book is deleted and its tombstone
 *   published, so every device keeps the same one.
 */
@Singleton
class ArticlesSync internal constructor(
    private val store: ArticleSyncStore,
    override val changes: Flow<Unit>,
    private val clock: () -> Long,
) : SyncExtension {
    @Inject
    constructor(db: ZenReadDatabase) : this(
        RoomArticleSyncStore(db),
        db.invalidationTracker.createFlow("articles", emitInitialState = false).map { },
        System::currentTimeMillis,
    )

    override val name = "articles"

    override val kinds = setOf(KIND)

    override suspend fun snapshot(device: String): List<SyncRecord> = store.transaction {
        store.articles().map { (book, article) -> article.record(book.hash, device) }
    }

    override suspend fun apply(records: List<SyncRecord>, device: String): ApplyResult {
        val obsolete = mutableListOf<File>()
        val result = store.transaction {
            val extra = mutableListOf<SyncRecord>()
            var applied = 0
            for (record in records) {
                if (record.kind != KIND || record.deleted) continue
                if (applyOne(record, device, extra, obsolete)) applied++
            }
            ApplyResult(applied, extra)
        }
        obsolete.forEach { it.delete() }
        return result
    }

    private suspend fun applyOne(
        record: SyncRecord,
        device: String,
        extra: MutableList<SyncRecord>,
        obsolete: MutableList<File>,
    ): Boolean {
        val data = record.data?.let(::decode) ?: return false
        val book = store.bookByHash(record.id) ?: return false
        val local = store.articleOf(book.id)
        if (local != null && SyncMerge.compare(local.record(book.hash, device), record) >= 0) return false

        val occupant = store.articleByUrl(data.url)?.takeIf { it.bookId != book.id }
        if (occupant != null) {
            val other = store.book(occupant.bookId)
            if (other != null) {
                val incomingWins = data.savedAt < occupant.savedAt ||
                    (data.savedAt == occupant.savedAt && record.id < other.hash)
                val loser = if (incomingWins) other else book
                delete(loser, device, extra, obsolete)
                if (!incomingWins) return true
            }
        }
        store.upsert(
            ArticleEntity(
                bookId = book.id,
                url = data.url,
                siteName = data.siteName,
                feedUrl = data.feedUrl,
                publishedAt = data.publishedAt,
                savedAt = data.savedAt,
                updatedAt = record.updatedAt,
            ),
        )
        return true
    }

    private suspend fun delete(book: SyncedBook, device: String, extra: MutableList<SyncRecord>, obsolete: MutableList<File>) {
        // The tombstone must beat the book's own record, even with a clock ahead of ours.
        val at = maxOf(clock(), book.updatedAt + 1)
        store.deleteBook(book, at)
        extra += SyncRecord(RecordKind.BOOK, book.hash, at, device, deleted = true)
        obsolete += book.files
    }

    override suspend fun syncFiles(folder: SyncFolder, device: String) = SyncExtension.FileReport()

    internal data class ArticleData(
        val url: String,
        val siteName: String,
        val feedUrl: String?,
        val publishedAt: Long?,
        val savedAt: Long,
    )

    internal companion object {
        const val KIND = "article"

        fun ArticleEntity.record(hash: String, device: String) = SyncRecord(
            kind = KIND,
            id = hash,
            updatedAt = updatedAt,
            device = device,
            data = encode(ArticleData(url, siteName, feedUrl, publishedAt, savedAt)),
        )

        fun encode(data: ArticleData): JsonObject = buildJsonObject {
            put("url", data.url)
            put("siteName", data.siteName)
            data.feedUrl?.let { put("feedUrl", it) }
            data.publishedAt?.let { put("publishedAt", it) }
            put("savedAt", data.savedAt)
        }

        fun decode(json: JsonObject): ArticleData? {
            fun string(key: String) = (json[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            fun long(key: String) = (json[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
            val url = string("url")?.takeIf { it.isNotBlank() } ?: return null
            return ArticleData(
                url = url,
                siteName = string("siteName").orEmpty(),
                feedUrl = string("feedUrl"),
                publishedAt = long("publishedAt"),
                savedAt = long("savedAt") ?: return null,
            )
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class ArticlesSyncModule {
    @Binds
    @IntoSet
    abstract fun articlesSync(sync: ArticlesSync): SyncExtension
}

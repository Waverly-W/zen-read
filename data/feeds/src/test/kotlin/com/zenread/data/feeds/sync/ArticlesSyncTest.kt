package com.zenread.data.feeds.sync

import com.zenread.core.database.ArticleEntity
import com.zenread.data.sync.engine.RecordKind
import com.zenread.data.sync.engine.SyncRecord
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArticlesSyncTest {
    private val store = FakeStore()
    private val sync = ArticlesSync(store, emptyFlow(), clock = { 5_000L })

    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)

    private fun article(bookId: Long, url: String = "https://example.com/p", savedAt: Long = 100, updatedAt: Long = 100) =
        ArticleEntity(bookId, url, "示例站", "https://example.com/feed", 42, savedAt, updatedAt)

    private fun remote(hash: String, url: String = "https://example.com/p", savedAt: Long = 100, updatedAt: Long = 200, json: String? = null) =
        SyncRecord(
            kind = "article",
            id = hash,
            updatedAt = updatedAt,
            device = "other",
            data = Json.parseToJsonElement(
                json ?: """{"url":"$url","siteName":"远端站","savedAt":$savedAt,"publishedAt":7}""",
            ).jsonObject,
        )

    @Test
    fun snapshotEncodesRows() = runTest {
        store.books[1] = SyncedBook(1, hashA, 10, emptyList())
        store.articles[1] = article(1)
        val record = sync.snapshot("me").single()
        assertEquals("article", record.kind)
        assertEquals(hashA, record.id)
        assertEquals(100L, record.updatedAt)
        assertEquals("me", record.device)
        assertEquals(
            Json.parseToJsonElement(
                """{"url":"https://example.com/p","siteName":"示例站","feedUrl":"https://example.com/feed","publishedAt":42,"savedAt":100}""",
            ),
            record.data,
        )
        // Round trip through the decoder.
        assertEquals(ArticlesSync.ArticleData("https://example.com/p", "示例站", "https://example.com/feed", 42, 100), ArticlesSync.decode(record.data!!))
    }

    @Test
    fun appliesNewerRemoteAndSkipsOlder() = runTest {
        store.books[1] = SyncedBook(1, hashA, 10, emptyList())
        store.articles[1] = article(1, updatedAt = 300)
        assertEquals(0, sync.apply(listOf(remote(hashA, updatedAt = 200)), "me").applied)
        assertEquals("示例站", store.articles[1]!!.siteName)

        assertEquals(1, sync.apply(listOf(remote(hashA, updatedAt = 400)), "me").applied)
        assertEquals(ArticleEntity(1, "https://example.com/p", "远端站", null, 7, 100, 400), store.articles[1])
    }

    @Test
    fun skipsRecordsForMissingBooksAndBadData() = runTest {
        val result = sync.apply(listOf(remote(hashA)), "me")
        assertEquals(0, result.applied)
        assertTrue(store.articles.isEmpty())

        store.books[1] = SyncedBook(1, hashA, 10, emptyList())
        val bad = listOf(
            remote(hashA, json = """{"siteName":"x","savedAt":1}"""),
            remote(hashA, json = """{"url":"https://x","siteName":"x"}"""),
            SyncRecord("article", hashA, 900, "other", deleted = true),
        )
        assertEquals(0, sync.apply(bad, "me").applied)
        assertTrue(store.articles.isEmpty())

        // Once the book is here, the same record applies.
        assertEquals(1, sync.apply(listOf(remote(hashA)), "me").applied)
    }

    @Test
    fun sameUrlKeepsEarlierSavedLocalBook() = runTest {
        store.books[1] = SyncedBook(1, hashA, 10, emptyList())
        store.books[2] = SyncedBook(2, hashB, 9_000, emptyList())
        store.articles[1] = article(1, savedAt = 100)
        val result = sync.apply(listOf(remote(hashB, savedAt = 150)), "me")
        assertEquals(1, result.applied)
        // The remote book lost: deleted with a tombstone that beats its own clock.
        assertNull(store.books[2])
        assertEquals(listOf(hashB to 9_001L), store.tombstones)
        assertEquals(listOf(SyncRecord(RecordKind.BOOK, hashB, 9_001L, "me", deleted = true)), result.toPublish)
        assertEquals(article(1, savedAt = 100), store.articles[1])
    }

    @Test
    fun sameUrlReplacesLaterSavedLocalBook() = runTest {
        store.books[1] = SyncedBook(1, hashB, 10, emptyList())
        store.books[2] = SyncedBook(2, hashA, 10, emptyList())
        store.articles[1] = article(1, savedAt = 150)
        val result = sync.apply(listOf(remote(hashA, savedAt = 100)), "me")
        assertEquals(1, result.applied)
        assertNull(store.books[1])
        assertNull(store.articles[1])
        assertEquals(listOf(SyncRecord(RecordKind.BOOK, hashB, 5_000L, "me", deleted = true)), result.toPublish)
        assertEquals(100L, store.articles[2]!!.savedAt)
    }

    @Test
    fun sameUrlSameTimeKeepsSmallerHash() = runTest {
        store.books[1] = SyncedBook(1, hashB, 10, emptyList())
        store.books[2] = SyncedBook(2, hashA, 10, emptyList())
        store.articles[1] = article(1, savedAt = 100)
        sync.apply(listOf(remote(hashA, savedAt = 100)), "me")
        assertNull(store.books[1])
        assertEquals("https://example.com/p", store.articles[2]!!.url)
    }

    private class FakeStore : ArticleSyncStore {
        val books = LinkedHashMap<Long, SyncedBook>()
        val articles = LinkedHashMap<Long, ArticleEntity>()
        val tombstones = mutableListOf<Pair<String, Long>>()

        override suspend fun <T> transaction(block: suspend () -> T): T = block()
        override suspend fun articles() = articles.values.map { books.getValue(it.bookId) to it }
        override suspend fun bookByHash(hash: String) = books.values.firstOrNull { it.hash == hash }
        override suspend fun book(id: Long) = books[id]
        override suspend fun articleOf(bookId: Long) = articles[bookId]
        override suspend fun articleByUrl(url: String) = articles.values.firstOrNull { it.url == url }
        override suspend fun upsert(article: ArticleEntity) {
            check(articles.values.none { it.url == article.url && it.bookId != article.bookId }) { "UNIQUE" }
            articles[article.bookId] = article
        }

        override suspend fun deleteBook(book: SyncedBook, at: Long) {
            books.remove(book.id)
            articles.remove(book.id)
            tombstones += book.hash to at
        }
    }
}

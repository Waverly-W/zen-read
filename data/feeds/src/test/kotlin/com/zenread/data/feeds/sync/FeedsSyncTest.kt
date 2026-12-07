package com.zenread.data.feeds.sync

import com.zenread.data.feeds.db.FeedSyncIds
import com.zenread.data.feeds.db.FeedsDatabase
import com.zenread.data.feeds.repo.FeedRepository
import com.zenread.data.feeds.testing.TestClock
import com.zenread.data.feeds.testing.candidate
import com.zenread.data.feeds.testing.parsedItem
import com.zenread.data.feeds.testing.testFeedsDatabase
import com.zenread.data.feeds.testing.testStore
import com.zenread.data.sync.engine.SyncRecord
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FeedsSyncTest {
    private val clock = TestClock()

    inner class Device(val name: String) {
        val db: FeedsDatabase = testFeedsDatabase()
        val store = testStore(db)
        val repo = FeedRepository(store, clock)
        val sync = FeedsSync(store)

        suspend fun snapshot() = sync.snapshot(name)

        /** What the engine does: apply the other side's records that are not already equal here. */
        suspend fun receive(records: List<SyncRecord>) = sync.apply(records, name)

        suspend fun view() = run {
            val folders = repo.observeFolders().first().associate { it.id to (it.name to it.sortOrder) }
            repo.observeFeeds().first().map { Triple(it.feed.url, it.feed.title to it.feed.fullText, it.folderIds.map(folders::getValue).toSet()) }.toSet() to
                folders.values.toSet()
        }
    }

    private val a = Device("a")
    private val b = Device("b")

    @After
    fun tearDown() {
        a.db.close()
        b.db.close()
    }

    @Test
    fun recordsRoundTrip() = runBlocking {
        val feed = a.repo.subscribe(candidate("https://example.com/feed?utm_source=x", listOf(parsedItem("1"))))
        clock.advance(10)
        val tech = a.repo.createFolder("技术")
        val daily = a.repo.createFolder("每日必读")
        a.repo.setFeedFolders(feed, listOf(tech, daily))
        clock.advance(10)
        a.repo.rename(feed, "改过的名字")
        a.repo.setFullText(feed, true)
        a.repo.subscribe(candidate("https://other.example/rss", emptyList()))

        val records = a.snapshot()
        assertEquals(setOf("feed", "feedfolder"), records.map { it.kind }.toSet())
        val feedRecord = records.single { it.data?.get("title")?.toString() == "\"改过的名字\"" }
        assertEquals(FeedSyncIds.feedId("https://example.com/feed"), feedRecord.id) // tracking params do not change the id
        val data = com.zenread.data.sync.engine.SyncJson.decodeFromJsonElement(FeedData.serializer(), feedRecord.data!!)
        assertEquals(FeedData("https://example.com/feed?utm_source=x", "改过的名字", true, data.folders), data)
        assertEquals(2, data.folders.size)

        assertEquals(4, b.receive(records).applied)
        assertEquals(a.view(), b.view())
        assertEquals(records.map { it.copy(device = "") }.toSet(), b.snapshot().map { it.copy(device = "") }.toSet())
        // Applying the same records again changes nothing.
        assertEquals(0, b.receive(records).applied)
        // Items are not synced: b fetches its own.
        assertTrue(b.repo.observeUnreadCounts().first().isEmpty())
    }

    @Test
    fun unsubscribeAndFolderDeletionTravelAsTombstones() = runBlocking {
        val feed = a.repo.subscribe(candidate("https://example.com/feed", emptyList()))
        val folder = a.repo.createFolder("A")
        a.repo.addToFolder(feed, folder)
        b.receive(a.snapshot())
        assertEquals(1, b.repo.observeFeeds().first().size)

        clock.advance(1000)
        a.repo.unsubscribe(feed)
        a.repo.deleteFolder(folder)
        val records = a.snapshot()
        assertTrue(records.all { it.deleted })
        assertEquals(2, b.receive(records).applied)
        assertTrue(b.repo.observeFeeds().first().isEmpty())
        assertTrue(b.repo.observeFolders().first().isEmpty())
        assertEquals(records.map { it.copy(device = "") }.toSet(), b.snapshot().map { it.copy(device = "") }.toSet())

        // An older live copy does not bring the feed back…
        val stale = SyncRecord(
            FeedSyncIds.KIND_FEED, FeedSyncIds.feedId("https://example.com/feed"), clock.now - 500, "c",
            data = com.zenread.data.sync.engine.SyncJson.encodeToJsonElement(FeedData.serializer(), FeedData("https://example.com/feed", "Old"))
                .let { it as kotlinx.serialization.json.JsonObject },
        )
        assertEquals(0, b.receive(listOf(stale)).applied)
        // …a newer one (subscribed again elsewhere) does, and clears the tombstone.
        assertEquals(1, b.receive(listOf(stale.copy(updatedAt = clock.now + 500))).applied)
        assertEquals(listOf("Old"), b.repo.observeFeeds().first().map { it.feed.title })
        assertTrue(b.snapshot().none { it.deleted && it.kind == FeedSyncIds.KIND_FEED })

        // Subscribing locally again removes the local tombstone too.
        a.repo.subscribe(candidate("https://example.com/feed", emptyList()))
        assertTrue(a.snapshot().none { it.deleted && it.kind == FeedSyncIds.KIND_FEED })
    }

    @Test
    fun newerLocalEditsWin() = runBlocking {
        val feed = a.repo.subscribe(candidate("https://example.com/feed", emptyList()))
        b.receive(a.snapshot())
        val old = a.snapshot()
        clock.advance(1000)
        val local = b.repo.observeFeeds().first().single().feed.id
        b.repo.rename(local, "B 的名字")
        assertEquals(0, b.receive(old).applied)
        assertEquals("B 的名字", b.repo.feed(local)!!.title)
        assertNull(a.repo.feed(feed)!!.lastError)
    }

    @Test
    fun changesIgnoreRefreshWrites() = runBlocking {
        val feed = a.repo.subscribe(candidate("https://example.com/feed", emptyList()))
        val next = async { withTimeout(5_000) { a.sync.changes.first() } }
        delay(300)
        a.db.feeds().recordParsed(feed, "\"etag\"", null, clock.now, null, null, null)
        a.repo.markAllSeen(com.zenread.data.feeds.repo.ItemFilter())
        delay(500)
        assertFalse(next.isCompleted)
        clock.advance(1000)
        a.repo.rename(feed, "x")
        next.await()
    }
}

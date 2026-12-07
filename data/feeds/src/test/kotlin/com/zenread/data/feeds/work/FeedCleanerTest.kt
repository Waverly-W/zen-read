package com.zenread.data.feeds.work

import com.zenread.data.feeds.repo.FeedRepository
import com.zenread.data.feeds.settings.FeedSettings
import com.zenread.data.feeds.testing.DAY
import com.zenread.data.feeds.testing.TestClock
import com.zenread.data.feeds.testing.candidate
import com.zenread.data.feeds.testing.parsedItem
import com.zenread.data.feeds.testing.testFeedsDatabase
import com.zenread.data.feeds.testing.testStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FeedCleanerTest {
    private val db = testFeedsDatabase()
    private val store = testStore(db)
    private val clock = TestClock()
    private val repo = FeedRepository(store, clock)
    private var settings = FeedSettings()
    private val cleaner = FeedCleaner(store, { settings }, clock)
    private val dao = db.feeds()

    @After
    fun tearDown() = db.close()

    private val allGuids = (0 until 30).map { "i$it" } + listOf("read-old", "read-new", "unread-old", "unread-new", "saved", "listed")

    private suspend fun guids(feedId: Long) = dao.storedItems(feedId, allGuids).map { it.guid }.toSet()

    @Test
    fun deletesByAgeButKeepsSavedAndStillListedItems() = runBlocking {
        val now = clock.now
        val feedId = repo.subscribe(
            candidate(
                "https://example.com/feed",
                listOf(
                    parsedItem("read-old", publishedAt = now - 200 * DAY),
                    parsedItem("read-new", publishedAt = now - 200 * DAY),
                    parsedItem("unread-old", publishedAt = now - 91 * DAY),
                    parsedItem("unread-new", publishedAt = now - 89 * DAY),
                    parsedItem("saved", publishedAt = now - 300 * DAY),
                ),
            ),
        )
        val ids = dao.storedItems(feedId, listOf("read-old", "read-new", "saved")).associate { it.guid to it.id }
        clock.now = now - 31 * DAY
        repo.markSeen(listOf(ids.getValue("read-old")))
        clock.now = now - 29 * DAY
        repo.markSeen(listOf(ids.getValue("read-new")))
        repo.setSavedBook(ids.getValue("saved"), 7)
        clock.now = now

        // The feed still lists every item: nothing goes, or the next refresh would re-add them unread.
        assertEquals(0, cleaner.clean())

        // A newer copy of the feed lists only "listed".
        clock.advance(1000)
        store.mergeItems(feedId, listOf(parsedItem("listed", publishedAt = now - 400 * DAY)), clock.now, queueFullText = false)
        dao.recordParsed(feedId, null, null, clock.now, null, null, null)

        assertEquals(2, cleaner.clean())
        assertEquals(setOf("read-new", "unread-new", "saved", "listed"), guids(feedId))

        settings = settings.copy(seenRetentionDays = 7, unseenRetentionDays = 30)
        assertEquals(2, cleaner.clean())
        assertEquals(setOf("saved", "listed"), guids(feedId))
    }

    @Test
    fun capsItemsPerFeedOldestFirst() = runBlocking {
        val now = clock.now
        val feedId = repo.subscribe(candidate("https://example.com/feed", (0 until 30).map { parsedItem("i$it", publishedAt = now - it * 1000L) }))
        val other = repo.subscribe(candidate("https://other.example/feed", (0 until 5).map { parsedItem("i$it", publishedAt = now - it * 1000L) }))
        val saved = dao.storedItems(feedId, listOf("i29")).single().id
        repo.setSavedBook(saved, 1)
        clock.advance(1000)
        store.mergeItems(feedId, emptyList(), clock.now, queueFullText = false)
        dao.recordParsed(feedId, null, null, clock.now, null, null, null)
        dao.recordParsed(other, null, null, clock.now, null, null, null)

        settings = settings.copy(maxItemsPerFeed = 10)
        assertEquals(19, cleaner.clean()) // i10..i28; i29 is on the shelf
        assertEquals((0 until 10).map { "i$it" }.toSet() + "i29", guids(feedId))
        assertEquals(5, guids(other).size)
    }
}

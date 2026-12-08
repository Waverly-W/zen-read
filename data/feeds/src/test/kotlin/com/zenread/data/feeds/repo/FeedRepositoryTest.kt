package com.zenread.data.feeds.repo

import com.zenread.data.feeds.db.FeedSyncIds
import com.zenread.data.feeds.db.FeedsDatabase
import com.zenread.data.feeds.db.FullTextStatus
import com.zenread.data.feeds.opml.Opml
import com.zenread.data.feeds.testing.TestClock
import com.zenread.data.feeds.testing.candidate
import com.zenread.data.feeds.testing.parsedItem
import com.zenread.data.feeds.testing.testFeedsDatabase
import com.zenread.data.feeds.testing.testStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FeedRepositoryTest {
    private val db: FeedsDatabase = testFeedsDatabase()
    private val store = testStore(db)
    private val clock = TestClock()
    private val repo = FeedRepository(store, clock)
    private val dao = db.feeds()

    @After
    fun tearDown() = db.close()

    private suspend fun unread(filter: ItemFilter = ItemFilter()) = repo.observeItems(filter, limit = 100).first()

    @Test
    fun subscribeStoresTheCandidatesItemsWithoutDownloading() = runBlocking {
        val id = repo.subscribe(candidate("https://example.com/feed", listOf(parsedItem("a"), parsedItem("b"))), title = "  My blog ")
        val feed = repo.feed(id)!!
        assertEquals("My blog", feed.title)
        assertEquals("local", feed.accountId)
        assertEquals(2, unread().size)
        assertEquals(mapOf(id to 2), repo.observeUnreadCounts().first())
        // Subscribing again keeps the one subscription.
        assertEquals(id, repo.subscribe(candidate("https://example.com/feed", listOf(parsedItem("c")))))
        assertEquals(1, repo.observeFeeds().first().size)
    }

    @Test
    fun unreadItemsStoredAfterATimeAreNew() = runBlocking {
        val before = clock.now - 1
        repo.subscribe(candidate("https://example.com/feed", listOf(parsedItem("a"))))
        val stored = clock.now
        assertTrue(repo.observeHasUnreadSince(before).first())
        assertFalse(repo.observeHasUnreadSince(stored).first())

        // Read since: no longer new.
        repo.markSeen(unread().map { it.id })
        assertFalse(repo.observeHasUnreadSince(before).first())
        assertEquals(stored, repo.now())
    }

    @Test
    fun mergeKeepsReadStateSavedBookExtractedTextAndFeedDates() = runBlocking {
        val id = repo.subscribe(
            candidate(
                "https://example.com/feed",
                listOf(
                    parsedItem("dated", publishedAt = 1_000L),
                    parsedItem("undated", publishedAt = 2_000L, fromFeed = false),
                    parsedItem("full", publishedAt = 3_000L),
                ),
            ),
        )
        val items = unread().associateBy { dao.item(it.id)!!.guid }
        repo.markSeen(listOf(items.getValue("dated").id))
        repo.setSavedBook(items.getValue("dated").id, 42)
        store.saveFullText(items.getValue("full").id, "<p>extracted article</p>")

        store.mergeItems(
            id,
            listOf(
                parsedItem("dated", title = "New title", publishedAt = 1_500L),
                parsedItem("undated", publishedAt = 9_000L, fromFeed = false),
                parsedItem("full", content = "<p>short</p>", publishedAt = 3_000L),
                parsedItem("fresh", publishedAt = 4_000L),
            ),
            now = clock.now,
            queueFullText = false,
        )
        val dated = dao.item(items.getValue("dated").id)!!
        assertEquals("New title", dated.title)
        assertEquals(1_500L, dated.publishedAt) // a real date replaces the old one
        assertNotNull(dated.seenAt)
        assertEquals(42L, dated.savedBookId)
        assertEquals(2_000L, dao.item(items.getValue("undated").id)!!.publishedAt) // fetch time does not
        val full = dao.item(items.getValue("full").id)!!
        assertEquals("<p>extracted article</p>", full.contentHtml)
        assertEquals(FullTextStatus.DONE, full.fullTextStatus)
        assertEquals(listOf("fresh", "full", "undated"), unread().map { dao.item(it.id)!!.guid })
    }

    @Test
    fun markAboveAndAllRespectTheFolderScope() = runBlocking {
        val a = repo.subscribe(candidate("https://a.example/feed", (1..4).map { parsedItem("a$it", publishedAt = it * 1000L) }))
        val b = repo.subscribe(candidate("https://b.example/feed", (1..2).map { parsedItem("b$it", publishedAt = it * 1000L + 500) }))
        val folder = repo.createFolder("技术")
        repo.setFeedFolders(a, listOf(folder))
        val inFolder = ItemFilter(folderId = folder)
        val list = unread(inFolder)
        assertEquals(4, list.size)
        // List is a4 a3 a2 a1; "above a2" = a4, a3.
        assertEquals(2, repo.markAboveSeen(list[2].id, inFolder))
        assertEquals(listOf("a2", "a1"), unread(inFolder).map { dao.item(it.id)!!.guid })
        assertEquals(2, unread(ItemFilter(feedId = b)).size)
        assertEquals(2, unread(ItemFilter(read = ReadFilter.READ)).size)

        assertEquals(2, repo.markAllSeen(inFolder))
        assertEquals(2, unread().size) // feed b untouched
        assertEquals(2, repo.markAllSeen(ItemFilter()))
        assertTrue(unread().isEmpty())
        assertEquals(emptyMap<Long, Int>(), repo.observeUnreadCounts().first())
    }

    @Test
    fun keysetPaging() = runBlocking {
        repo.subscribe(candidate("https://example.com/feed", (1..5).map { parsedItem("i$it", publishedAt = 1000L) }))
        val first = repo.observeItems(ItemFilter(), limit = 2).first()
        val second = repo.observeItems(ItemFilter(), limit = 2, after = first.last()).first()
        val third = repo.observeItems(ItemFilter(), limit = 2, after = second.last()).first()
        assertEquals(5, (first + second + third).map { it.id }.toSet().size)
        assertEquals(1, third.size)
    }

    @Test
    fun unsubscribeCascadesAndWritesATombstone() = runBlocking {
        val id = repo.subscribe(candidate("https://example.com/feed", listOf(parsedItem("x", title = "人工智能的未来"))))
        val folder = repo.createFolder("每日必读")
        repo.addToFolder(id, folder)
        assertEquals(1, repo.search("人工智能").size)
        repo.unsubscribe(id)
        assertNull(repo.feed(id))
        assertTrue(unread().isEmpty())
        assertTrue(dao.links().isEmpty())
        assertTrue(repo.search("人工智能").isEmpty())
        val tombstone = dao.tombstone(FeedSyncIds.KIND_FEED, FeedSyncIds.feedId("https://example.com/feed"))
        assertEquals(clock.now, tombstone!!.deletedAt)

        repo.deleteFolder(folder)
        assertNotNull(dao.tombstones().singleOrNull { it.kind == FeedSyncIds.KIND_FOLDER })
    }

    @Test
    fun chineseFullTextSearch() = runBlocking {
        assertTrue(db.hasFts())
        repo.subscribe(
            candidate(
                "https://example.com/feed",
                listOf(
                    parsedItem("1", title = "周末读书笔记", content = "<p>这本书讲的是<b>深度学习</b>在自然语言处理里的应用。</p>"),
                    parsedItem("2", title = "Kotlin coroutines", content = "<p>Structured concurrency explained</p>"),
                    parsedItem("3", title = "学习做饭", content = "<p>今天学会了红烧肉。</p>"),
                ),
            ),
        )
        assertEquals(listOf("周末读书笔记"), repo.search("深度学习").map { it.title })
        assertEquals(listOf("周末读书笔记"), repo.search("自然语言").map { it.title })
        assertEquals(setOf("周末读书笔记", "学习做饭"), repo.search("学习").map { it.title }.toSet())
        assertEquals(listOf("Kotlin coroutines"), repo.search("CONCURRENCY").map { it.title })
        assertTrue(repo.search("红烧鱼").isEmpty())
        assertTrue(repo.search("  ").isEmpty())

        // Extracted text is searchable too.
        val id = unread().first { it.title == "学习做饭" }.id
        store.saveFullText(id, "<p>番茄炒蛋的做法</p>")
        assertEquals(listOf("学习做饭"), repo.search("番茄").map { it.title })
        assertTrue(repo.search("红烧肉").isEmpty())
    }

    @Test
    fun opmlRoundTripKeepsNamesAndFolders() = runBlocking {
        val opml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <opml version="2.0"><head><title>t</title></head><body>
              <outline text="技术">
                <outline text="Tom &amp; Jerry's blog" xmlUrl="https://tj.example/feed?a=1&amp;b=2" htmlUrl="https://tj.example/"/>
                <outline text="Both" xmlUrl="https://both.example/rss"/>
              </outline>
              <outline text="每日必读">
                <outline text="Both" xmlUrl="https://both.example/rss"/>
              </outline>
              <outline text="Loose" xmlUrl="https://loose.example/atom.xml"/>
              <outline text="Broken" xmlUrl="not a url"/>
            </body></opml>
        """.trimIndent()
        val result = repo.importOpml(opml.toByteArray())
        assertEquals(3, result.added.size)
        assertEquals(0, result.alreadySubscribed)
        assertEquals(listOf("Broken"), result.failed.map { it.title })
        val feeds = repo.observeFeeds().first().associateBy { it.feed.url }
        assertEquals("Tom & Jerry's blog", feeds.getValue("https://tj.example/feed?a=1&b=2").feed.title)
        assertEquals(2, feeds.getValue("https://both.example/rss").folderIds.size)
        assertTrue(feeds.getValue("https://loose.example/atom.xml").folderIds.isEmpty())

        val exported = repo.exportOpml()
        assertTrue(exported.contains("xmlUrl=\"https://tj.example/feed?a=1&amp;b=2\""))

        val db2 = testFeedsDatabase()
        try {
            val other = FeedRepository(testStore(db2), clock)
            val again = other.importOpml(exported.toByteArray())
            assertEquals(3, again.added.size)
            assertTrue(again.failed.isEmpty())
            val summary = { r: FeedRepository ->
                runBlocking {
                    val folders = r.observeFolders().first().associate { it.id to it.name }
                    r.observeFeeds().first().map { it.feed.url to it.feed.title to it.folderIds.map(folders::getValue).toSet() }.toSet()
                }
            }
            assertEquals(summary(repo), summary(other))
            // Importing the same file again adds nothing.
            val third = other.importOpml(exported.toByteArray())
            assertTrue(third.added.isEmpty())
            assertEquals(3, third.alreadySubscribed)
        } finally {
            db2.close()
        }
        assertEquals(3, Opml.parse(exported.toByteArray()).feeds().map { it.feed.xmlUrl }.toSet().size)
    }

    @Test
    fun foldersAndFeedSettingsBumpTheSyncClock() = runBlocking {
        val id = repo.subscribe(candidate("https://example.com/feed", listOf(parsedItem("a"))))
        val created = repo.feed(id)!!.updatedAt
        clock.advance(1000)
        repo.rename(id, "新名字")
        assertEquals(clock.now, repo.feed(id)!!.updatedAt)
        clock.advance(1000)
        val folder = repo.createFolder("A")
        assertEquals(folder, repo.createFolder(" A "))
        repo.setFeedFolders(id, listOf(folder))
        assertEquals(clock.now, repo.feed(id)!!.updatedAt)
        clock.advance(1000)
        repo.setFullText(id, true)
        val feed = repo.feed(id)!!
        assertTrue(feed.fullText)
        assertEquals(clock.now, feed.updatedAt)
        assertTrue(feed.updatedAt > created)
        assertEquals(FullTextStatus.PENDING, dao.item(unread().single().id)!!.fullTextStatus)
        clock.advance(1000)
        repo.setAiSummary(id, true) // local only
        assertEquals(feed.updatedAt, repo.feed(id)!!.updatedAt)

        val b = repo.createFolder("B")
        repo.reorderFolders(listOf(b, folder))
        assertEquals(listOf("B", "A"), repo.observeFolders().first().map { it.name })
    }

    @Test
    fun rewriteUrlsMovesFeedsAndTombstonesTheOldId() = runBlocking {
        val id = repo.subscribe(candidate("https://hub.old/bilibili/user/video/1", listOf(parsedItem("a"))))
        repo.subscribe(candidate("https://other.example/feed", listOf(parsedItem("b"))))
        val changed = repo.rewriteUrls { if (it.startsWith("https://hub.old/")) "https://hub.new/" + it.removePrefix("https://hub.old/") else null }
        assertEquals(1, changed)
        assertEquals("https://hub.new/bilibili/user/video/1", repo.feed(id)!!.url)
        assertNotNull(dao.tombstone(FeedSyncIds.KIND_FEED, FeedSyncIds.feedId("https://hub.old/bilibili/user/video/1")))
        assertFalse(unread().isEmpty())
    }
}

package com.zenread.data.feeds.testing

import android.content.Context
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.zenread.data.feeds.db.FeedStore
import com.zenread.data.feeds.db.FeedsDatabase
import com.zenread.data.feeds.discovery.DiscoverySource
import com.zenread.data.feeds.discovery.FeedCandidate
import com.zenread.data.feeds.parser.FeedFormat
import com.zenread.data.feeds.parser.ParsedFeed
import com.zenread.data.feeds.parser.ParsedItem
import kotlinx.coroutines.Dispatchers

/**
 * An in-memory `feeds.db` opened as the app opens it: on the bundled SQLite (here its JVM build,
 * `sqlite-bundled-jvm`), so FTS5 and window functions behave as on a device.
 */
fun testFeedsDatabase(): FeedsDatabase =
    Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FeedsDatabase::class.java)
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .addCallback(FeedsDatabase.FtsCallback)
        .build()

fun testStore(db: FeedsDatabase = testFeedsDatabase()) = FeedStore(db)

/** A mutable clock for tests. */
class TestClock(var now: Long = 1_800_000_000_000L) : () -> Long {
    override fun invoke(): Long = now

    fun advance(millis: Long) {
        now += millis
    }
}

const val DAY = 24L * 60 * 60 * 1000

fun parsedItem(
    id: String,
    title: String = "Title $id",
    content: String? = "<p>Content of $id</p>",
    publishedAt: Long = 1_700_000_000_000L,
    fromFeed: Boolean = true,
    url: String? = "https://example.com/$id",
    summary: String? = null,
) = ParsedItem(
    id = id,
    url = url,
    title = title,
    author = null,
    contentHtml = content,
    summary = summary,
    imageUrl = null,
    publishedAt = publishedAt,
    publishedAtFromFeed = fromFeed,
    categories = emptyList(),
    enclosures = emptyList(),
)

fun parsedFeed(items: List<ParsedItem>, title: String = "Example") = ParsedFeed(
    format = FeedFormat.RSS,
    title = title,
    siteUrl = "https://example.com/",
    selfUrl = null,
    description = null,
    iconUrl = "https://example.com/icon.png",
    items = items,
)

fun candidate(url: String, items: List<ParsedItem>, title: String = "Example") = FeedCandidate(
    url = url,
    title = title,
    siteUrl = "https://example.com/",
    iconUrl = null,
    latestItemTitle = items.firstOrNull()?.title,
    source = DiscoverySource.DIRECT,
    feed = parsedFeed(items, title),
)

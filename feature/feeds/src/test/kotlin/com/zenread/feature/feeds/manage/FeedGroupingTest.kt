package com.zenread.feature.feeds.manage

import com.zenread.data.feeds.db.FeedFolderEntity
import com.zenread.data.feeds.repo.FeedSummary
import com.zenread.feature.feeds.list.RelativeTime
import com.zenread.feature.feeds.testing.feedEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedGroupingTest {
    private fun folder(id: Long, name: String, order: Int) = FeedFolderEntity(id = id, uuid = "u$id", name = name, sortOrder = order, updatedAt = 0)

    private fun summary(id: Long, title: String, folders: Set<Long>, unread: Int = 0) = FeedSummary(feedEntity(id, title), folders, unread)

    @Test
    fun groupsByFolderInOrderThenLooseFeeds() {
        val folders = listOf(folder(1, "Tech", 1), folder(2, "Daily", 0), folder(3, "Empty", 2))
        val feeds = listOf(
            summary(10, "b blog", setOf(1, 2), unread = 3),
            summary(11, "A blog", setOf(1), unread = 2),
            summary(12, "Loose", emptySet()),
        )

        val groups = FeedGrouping.group(feeds, folders)

        assertEquals(listOf("Daily", "Tech", "Empty", null), groups.map { it.folder?.name })
        assertEquals(listOf("b blog"), groups[0].feeds.map { it.feed.title })
        // A feed in two folders shows in both; titles sort case-insensitively.
        assertEquals(listOf("A blog", "b blog"), groups[1].feeds.map { it.feed.title })
        assertEquals(5, groups[1].unreadCount)
        assertEquals(emptyList<String>(), groups[2].feeds.map { it.feed.title })
        assertNull(groups[3].folder)
        assertEquals(listOf("Loose"), groups[3].feeds.map { it.feed.title })
    }

    @Test
    fun movesFolders() {
        val folders = listOf(folder(1, "a", 0), folder(2, "b", 1), folder(3, "c", 2))
        assertEquals(listOf(2L, 1L, 3L), FeedGrouping.move(folders, 2, -1))
        assertEquals(listOf(1L, 3L, 2L), FeedGrouping.move(folders, 2, 1))
        assertEquals(listOf(1L, 2L, 3L), FeedGrouping.move(folders, 1, -1))
    }

    @Test
    fun relativeTimeBuckets() {
        val now = 10L * 24 * 3600_000
        assertEquals(RelativeTime.JustNow, RelativeTime.of(now - 5_000, now))
        assertEquals(RelativeTime.JustNow, RelativeTime.of(now + 60_000, now))
        assertEquals(RelativeTime.Minutes(5), RelativeTime.of(now - 5 * 60_000, now))
        assertEquals(RelativeTime.Hours(3), RelativeTime.of(now - 3 * 3600_000, now))
        assertEquals(RelativeTime.Days(2), RelativeTime.of(now - 2 * 24 * 3600_000, now))
        assertEquals(RelativeTime.Date(0), RelativeTime.of(0, now))
    }
}

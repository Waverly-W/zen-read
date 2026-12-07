// Retention rules after Twine's PostsCleanUpWorker / `deleteReadPosts` (https://github.com/msasikanth/twine,
// GPL-3.0) and Capy Reader's `articles.sq` `deleteArticles` (https://github.com/jocmp/capyreader,
// GPL-3.0): read items go after a period, bookmarked / saved ones never. Changes: separate periods for
// read and unread items, a per-feed cap, and items the feed still lists are kept (else the next
// refresh would bring them back unread).
package com.zenread.data.feeds.work

import com.zenread.data.feeds.db.FeedStore
import com.zenread.data.feeds.settings.FeedSettings
import com.zenread.data.feeds.settings.FeedSettingsRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Deletes old items (docs/feeds.md §5.4): read more than [FeedSettings.seenRetentionDays] ago,
 * unread and published more than [FeedSettings.unseenRetentionDays] ago, and beyond the newest
 * [FeedSettings.maxItemsPerFeed] of a feed. Never items saved to the shelf, nor items the feed's
 * latest copy still lists.
 */
@Singleton
class FeedCleaner internal constructor(
    private val store: FeedStore,
    private val settings: suspend () -> FeedSettings,
    private val clock: () -> Long,
) {
    @Inject
    constructor(store: FeedStore, settings: FeedSettingsRepository) : this(store, settings::current, System::currentTimeMillis)

    /** Returns how many items were deleted. */
    suspend fun clean(): Int {
        val current = settings()
        val now = clock()
        val dao = store.dao
        return store.transaction {
            val expired = dao.expiredItems(
                seenBefore = now - current.seenRetentionDays * DAY_MILLIS,
                unseenBefore = now - current.unseenRetentionDays * DAY_MILLIS,
            ).toSet()
            val overflow = dao.overflowItems(current.maxItemsPerFeed).toSet()
            (expired + overflow).chunked(CHUNK).sumOf { dao.deleteItems(it) }
        }
    }

    private companion object {
        const val DAY_MILLIS = 24L * 60 * 60 * 1000
        const val CHUNK = 500
    }
}

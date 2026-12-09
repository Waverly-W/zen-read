package com.zenread.feature.feeds

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/**
 * Subscription management: feeds grouped by folder (docs/feeds.md §9). [failingOnly] opens it on
 * the 「失败」 filter (from the failing-feeds banner).
 */
@Serializable
data class FeedManageKey(val failingOnly: Boolean = false) : NavKey

/** One subscription: rename, folders, full text, unsubscribe. */
@Serializable
data class FeedDetailKey(val feedId: Long) : NavKey

/** Add a subscription by address, feed URL or RSSHub route. */
@Serializable
data object AddFeedKey : NavKey

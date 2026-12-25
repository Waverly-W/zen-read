// Refresh loop adapted from Capy Reader (https://github.com/jocmp/capyreader, GPL-3.0) at 7639ad30:
// capy/src/main/java/com/jocmp/capy/accounts/local/LocalAccountDelegate.kt (`refreshFeeds`: a
// Semaphore of 4 around per-feed fetches; `refreshFeed`: conditional GET, 304 keeps the stored
// validators, items saved in one transaction). Changes for Zen Read: feeds of one host run one after
// another; 429/503 pause the host (Retry-After or exponential backoff); failures are counted per feed
// and a feed failing for 7 days is tried once a day; summary-only detection and a full-text queue
// (docs/feeds.md §5.1–§5.3, §7).
package com.zenread.data.feeds.work

import android.util.Log
import com.zenread.data.feeds.db.FeedEntity
import com.zenread.data.feeds.db.FeedSearchText
import com.zenread.data.feeds.db.FeedStore
import com.zenread.data.feeds.db.FullTextStatus
import com.zenread.data.feeds.db.PendingFullText
import com.zenread.data.feeds.fetch.ConditionalGet
import com.zenread.data.feeds.fetch.FeedFetcher
import com.zenread.data.feeds.fetch.FetchResult
import com.zenread.data.feeds.parser.FeedParser
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** How one feed's refresh went. */
enum class RefreshOutcome {
    /** Parsed a new copy (it may have had no new items). */
    UPDATED,
    NOT_MODIFIED,
    FAILED,

    /** 429 / 503, or its host was paused by one earlier in this run. */
    RATE_LIMITED,

    /** Not due: paused by Retry-After / backoff, or failing for a week and tried today already. */
    SKIPPED,
}

data class FeedRefreshResult(
    val feedId: Long,
    val outcome: RefreshOutcome,
    val newItems: Int = 0,
    val error: String? = null,
)

/** [done] of [total] feeds (or articles) handled so far in the running batch. */
data class BatchProgress(val done: Int, val total: Int)

data class RefreshSummary(val results: List<FeedRefreshResult>) {
    val newItems: Int get() = results.sumOf { it.newItems }
    val failed: List<FeedRefreshResult> get() = results.filter { it.outcome == RefreshOutcome.FAILED || it.outcome == RefreshOutcome.RATE_LIMITED }
}

/**
 * Refreshes feeds (docs/feeds.md §5). Used directly for pull-to-refresh and by [FeedRefreshWorker].
 * One refresh runs at a time; a second call waits for the first and then runs.
 *
 * - At most [MAX_CONCURRENT] downloads at once, and feeds of the same host one after another.
 * - Conditional GET with the stored `ETag` / `Last-Modified`; a 304 changes nothing else.
 * - 429 / 503 pause the host for `Retry-After` (else 15 min doubling per consecutive failure, at most
 *   a day): the feed gets `next_fetch_at` and the host's remaining feeds wait for the next run.
 * - Other failures are counted (`error_count`, `last_error`); after [DEGRADE_AFTER_MILLIS] of failing,
 *   scheduled refreshes try the feed only once a day.
 * - Full-text extraction of 「抓取全文」 feeds is separate ([extractPendingOnUnmetered]): callers run it
 *   after a refresh, so [isRefreshing] and the refresh lock only cover downloading the feeds. Each
 *   extraction loads a page in an off-screen WebView (up to 20 s), and a pull-to-refresh spinner
 *   should not wait for twenty of them.
 */
@Singleton
class FeedRefresher internal constructor(
    private val store: FeedStore,
    private val fetcher: FeedFetcher,
    private val network: NetworkState,
    private val fullText: FullTextSource,
    private val clock: () -> Long,
) {
    @Inject
    constructor(store: FeedStore, fetcher: FeedFetcher, network: NetworkState, fullText: FullTextSource) :
        this(store, fetcher, network, fullText, System::currentTimeMillis)

    private val dao get() = store.dao
    private val mutex = Mutex()
    private val extractMutex = Mutex()
    private val running = MutableStateFlow(false)
    private val refreshProgressFlow = MutableStateFlow<BatchProgress?>(null)
    private val fullTextProgressFlow = MutableStateFlow<BatchProgress?>(null)

    /** Paused hosts: host → epoch millis it may be contacted again. Kept for the life of the process. */
    private val hostPausedUntil = ConcurrentHashMap<String, Long>()

    /** True while feeds are being downloaded and merged; not during full-text extraction. */
    val isRefreshing: StateFlow<Boolean> = running.asStateFlow()

    /** Feeds downloaded of those due in the running refresh; null when none runs (or none is due). */
    val refreshProgress: StateFlow<BatchProgress?> = refreshProgressFlow.asStateFlow()

    /** Articles tried of the running full-text batch ([extractPendingFullText]); null otherwise. */
    val fullTextProgress: StateFlow<BatchProgress?> = fullTextProgressFlow.asStateFlow()

    /**
     * Refreshes every feed. [manual] (pull-to-refresh, opening the tab) ignores the once-a-day rule
     * for long-failing feeds; Retry-After pauses still apply.
     */
    suspend fun refreshAll(manual: Boolean = true): RefreshSummary = locked {
        val now = clock()
        run(dao.feeds().filter { isDue(it, now, manual) }, now)
    }

    /**
     * Opening the 「订阅」 tab (docs/feeds.md §5.1): only feeds not fetched within [maxAgeMillis]
     * (the background interval), plus failing ones. Long-failing feeds keep the once-a-day rule.
     * Waits for a running refresh first, so a scheduled refresh that just ran leaves nothing to do.
     */
    suspend fun refreshStale(maxAgeMillis: Long): RefreshSummary = locked {
        val now = clock()
        run(dao.feeds().filter { isStale(it, now, maxAgeMillis) && isDue(it, now, manual = false) }, now)
    }

    /** Refreshes the given feeds now (e.g. right after an OPML import). */
    suspend fun refresh(feedIds: Collection<Long>): RefreshSummary = locked {
        val now = clock()
        val wanted = feedIds.toSet()
        run(dao.feeds().filter { it.id in wanted && isDue(it, now, manual = true) }, now)
    }

    /**
     * After a refresh: extracts queued items of 「抓取全文」 feeds ([extractPendingFullText]) when the
     * network is unmetered, else does nothing. Batches run one after another; returns how many
     * items were extracted.
     */
    suspend fun extractPendingOnUnmetered(limit: Int = FULL_TEXT_BATCH): Int {
        if (!network.isUnmetered()) return 0
        return extractMutex.withLock { extractPendingFullText(limit) }
    }

    /**
     * Extracts up to [limit] queued items of 「抓取全文」 feeds, newest first. Returns how many
     * succeeded. Runs regardless of the network; see [extractPendingOnUnmetered].
     */
    suspend fun extractPendingFullText(limit: Int = FULL_TEXT_BATCH): Int {
        val batch = dao.pendingFullText(limit)
        if (batch.isEmpty()) return 0
        try {
            return extractBatch(batch)
        } finally {
            fullTextProgressFlow.value = null
        }
    }

    private suspend fun extractBatch(batch: List<PendingFullText>): Int {
        var done = 0
        for ((index, pending) in batch.withIndex()) {
            fullTextProgressFlow.value = BatchProgress(index, batch.size)
            val html = try {
                fullText.extract(pending.url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Full text failed for ${pending.url}", e)
                null
            }
            if (html.isNullOrBlank()) {
                dao.setFullTextStatus(listOf(pending.id), FullTextStatus.FAILED)
            } else {
                store.saveFullText(pending.id, html)
                done++
            }
        }
        return done
    }

    /**
     * Extracts one item's article right away, when the reader opens an item whose feed only carries
     * a summary (docs/feeds.md §7). Runs on any network and whatever the feed's 「抓取全文」 switch.
     * The article replaces `content_html` only when it has more text than the feed's content.
     * A page without an article marks the item [FullTextStatus.FAILED]; a network error changes
     * nothing, so the next open tries again. Returns whether the item now holds an extracted article.
     */
    suspend fun extractNow(itemId: Long): Boolean {
        val item = dao.item(itemId) ?: return false
        if (item.fullTextStatus == FullTextStatus.DONE) return true
        val url = item.url?.takeIf { it.isNotBlank() } ?: return false
        val html = try {
            fullText.extract(url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Full text failed for $url", e)
            return false
        }
        val textLength = withContext(Dispatchers.Default) { html?.let(FeedSearchText::plainText)?.length ?: 0 }
        if (html.isNullOrBlank() || textLength <= item.textLength) {
            dao.setFullTextStatus(listOf(itemId), FullTextStatus.FAILED)
            return false
        }
        store.saveFullText(itemId, html)
        return true
    }

    /** Off the caller's thread: pull-to-refresh starts on the main one, and feeds are parsed here. */
    private suspend fun locked(block: suspend () -> RefreshSummary): RefreshSummary = mutex.withLock {
        running.value = true
        try {
            withContext(Dispatchers.IO) { block() }
        } finally {
            running.value = false
        }
    }

    /** Failing feeds always count: an offline open also sets `last_fetched_at`. */
    private fun isStale(feed: FeedEntity, now: Long, maxAgeMillis: Long): Boolean =
        feed.errorSince != null || now - (feed.lastFetchedAt ?: 0) >= maxAgeMillis

    private fun isDue(feed: FeedEntity, now: Long, manual: Boolean): Boolean {
        if (now < feed.nextFetchAt) return false
        if (manual) return true
        val since = feed.errorSince ?: return true
        if (now - since < DEGRADE_AFTER_MILLIS) return true
        return now - (feed.lastFetchedAt ?: 0) >= DAY_MILLIS
    }

    private suspend fun run(feeds: List<FeedEntity>, now: Long): RefreshSummary {
        if (feeds.isEmpty()) return RefreshSummary(emptyList())
        val gate = Semaphore(MAX_CONCURRENT)
        refreshProgressFlow.value = BatchProgress(0, feeds.size)
        try {
            val results = coroutineScope {
                feeds.groupBy { hostOf(it.url) }.map { (host, sameHost) ->
                    async {
                        sameHost.map { feed ->
                            val pausedUntil = hostPausedUntil[host]
                            if (pausedUntil != null && clock() < pausedUntil) {
                                FeedRefreshResult(feed.id, RefreshOutcome.RATE_LIMITED, error = "host paused")
                            } else {
                                gate.withPermit { refreshOne(feed, host) }
                            }.also { refreshProgressFlow.update { it?.copy(done = it.done + 1) } }
                        }
                    }
                }.awaitAll().flatten()
            }
            return RefreshSummary(results)
        } finally {
            refreshProgressFlow.value = null
        }
    }

    private suspend fun refreshOne(feed: FeedEntity, host: String): FeedRefreshResult {
        val now = clock()
        val result = try {
            fetcher.fetch(feed.url, ConditionalGet(feed.etag, feed.lastModified))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FetchResult.Failed(FetchResult.Reason.NETWORK, message = e.message ?: e.javaClass.simpleName)
        }
        return when (result) {
            is FetchResult.NotModified -> {
                dao.recordNotModified(feed.id, result.conditionalGet.etag, result.conditionalGet.lastModified, now)
                FeedRefreshResult(feed.id, RefreshOutcome.NOT_MODIFIED)
            }
            is FetchResult.Fetched -> {
                val parsed = FeedParser.parseOrNull(result.bytes, result.charset, result.finalUrl, now)
                if (parsed == null) {
                    fail(feed, "not a feed", now, nextFetchAt = 0)
                } else {
                    val merge = try {
                        store.mergeItems(feed.id, parsed.items, now, queueFullText = feed.fullText)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Saving ${feed.url} failed", e)
                        return fail(feed, "save failed: ${e.message}", now, nextFetchAt = 0)
                    }
                    dao.recordParsed(
                        id = feed.id,
                        etag = result.etag,
                        lastModified = result.lastModified,
                        now = now,
                        siteUrl = parsed.siteUrl,
                        iconUrl = parsed.iconUrl,
                        title = parsed.title.takeIf { it.isNotBlank() },
                    )
                    store.updateFullTextSuggestion(feed.id)
                    FeedRefreshResult(feed.id, RefreshOutcome.UPDATED, newItems = merge.inserted.size)
                }
            }
            is FetchResult.Failed -> {
                if (result.isRateLimited) {
                    val pause = (result.retryAfterMillis ?: backoff(feed.errorCount + 1)).coerceIn(0, DAY_MILLIS)
                    hostPausedUntil[host] = now + pause
                    fail(feed, describe(result), now, nextFetchAt = now + pause).copy(outcome = RefreshOutcome.RATE_LIMITED)
                } else {
                    fail(feed, describe(result), now, nextFetchAt = 0)
                }
            }
        }
    }

    private suspend fun fail(feed: FeedEntity, error: String, now: Long, nextFetchAt: Long): FeedRefreshResult {
        dao.recordFailure(feed.id, error, now, nextFetchAt)
        return FeedRefreshResult(feed.id, RefreshOutcome.FAILED, error = error)
    }

    companion object {
        private const val TAG = "ZenFeeds"
        const val MAX_CONCURRENT = 4
        const val FULL_TEXT_BATCH = 20
        const val HOUR_MILLIS = 60L * 60 * 1000
        const val DAY_MILLIS = 24 * HOUR_MILLIS
        const val DEGRADE_AFTER_MILLIS = 7 * DAY_MILLIS
        private const val BACKOFF_BASE_MILLIS = 15L * 60 * 1000

        /** 15 min, 30 min, 1 h … capped at a day, for the [failures]-th consecutive rate limit. */
        internal fun backoff(failures: Int): Long {
            val shift = (failures - 1).coerceIn(0, 10)
            return (BACKOFF_BASE_MILLIS shl shift).coerceAtMost(DAY_MILLIS)
        }

        internal fun hostOf(url: String): String = url.toHttpUrlOrNull()?.host ?: url

        /** Short, stable text for `last_error` (shown on the subscription list). */
        internal fun describe(failure: FetchResult.Failed): String = when (failure.reason) {
            FetchResult.Reason.HTTP -> "HTTP ${failure.httpCode}"
            FetchResult.Reason.NETWORK -> "network: ${failure.message.orEmpty()}".trimEnd(' ', ':')
            FetchResult.Reason.INVALID_URL -> "invalid url"
            FetchResult.Reason.NOT_A_FEED -> "not a feed"
            FetchResult.Reason.TOO_LARGE -> "too large"
        }
    }
}

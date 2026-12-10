package com.zenread.feature.feeds.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.feeds.db.FeedFolderEntity
import com.zenread.data.feeds.db.FeedItemRow
import com.zenread.data.feeds.repo.FeedSummary
import com.zenread.data.feeds.repo.ItemFilter
import com.zenread.data.feeds.repo.ReadFilter
import com.zenread.data.feeds.save.SaveFailure
import com.zenread.data.feeds.save.SaveResult
import com.zenread.feature.feeds.data.FeedActivity
import com.zenread.feature.feeds.data.FeedsGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Feeds and folders for the chips, and which feeds are failing. */
data class FeedsOverview(
    val feeds: List<FeedSummary>,
    val folders: List<FeedFolderEntity>,
) {
    val hasFeeds: Boolean get() = feeds.isNotEmpty()
    val failing: List<FeedSummary> get() = feeds.filter { it.hasError }

    /** Unread items of every feed: the 「全部」 chip. */
    val unreadTotal: Int get() = feeds.sumOf { it.unreadCount }

    /** Unread items of the feeds in [folderId]; an item belongs to one feed, so none is counted twice. */
    fun unreadIn(folderId: Long): Int = feeds.sumOf { if (folderId in it.folderIds) it.unreadCount else 0 }

    fun unreadOf(feedId: Long): Int = feeds.firstOrNull { it.feed.id == feedId }?.unreadCount ?: 0
}

/** The item list and whether more can be loaded. [items] is null until the first load. */
data class FeedItems(val items: List<FeedItemRow>?, val canLoadMore: Boolean)

sealed interface FeedsEvent {
    data class Open(val itemId: Long, val target: OpenTarget) : FeedsEvent

    data class Saved(val bookId: Long, val alreadyExisted: Boolean) : FeedsEvent

    data class SaveFailed(val reason: SaveFailure?) : FeedsEvent

    /** Marked read by a swipe; offers undo. */
    data class MarkedRead(val itemId: Long) : FeedsEvent

    data class MarkedMany(val count: Int) : FeedsEvent

    /**
     * Pull-to-refresh finished: [newItems] arrived and [failed] feeds could not be refreshed;
     * [error] when the refresh itself broke off.
     */
    data class Refreshed(val newItems: Int, val failed: Int, val error: Boolean = false) : FeedsEvent

    /** Unsubscribed from the long-pressed article's feed. */
    data class Unsubscribed(val feedTitle: String) : FeedsEvent
}

/** The 「订阅」 tab (docs/feeds.md §9). */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class FeedsViewModel @Inject constructor(
    private val gateway: FeedsGateway,
    /** The list an article is opened from, for 「上一篇 / 下一篇」 in the reader. */
    private val readingQueue: FeedReadingQueue,
) : ViewModel() {
    private val opener = ArticleOpener(gateway)

    private val _filter = MutableStateFlow(ItemFilter())
    val filter: StateFlow<ItemFilter> = _filter.asStateFlow()

    private val limit = MutableStateFlow(PAGE)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val events = Channel<FeedsEvent>(Channel.BUFFERED)
    val eventFlow: Flow<FeedsEvent> = events.receiveAsFlow()

    val refreshing: StateFlow<Boolean> = gateway.isRefreshing

    /** Background refresh or full-text progress: a small pill instead of a spinner. */
    val activity: StateFlow<FeedActivity?> = gateway.observeActivity()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val overview: StateFlow<FeedsOverview?> = combine(gateway.observeFeeds(), gateway.observeFolders(), ::FeedsOverview)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val items: StateFlow<FeedItems> = combine(_filter, limit) { f, l -> f to l }
        .flatMapLatest { (f, l) -> gateway.observeItems(f, l).map { FeedItems(it, canLoadMore = it.size >= l) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FeedItems(null, false))

    /** Search results while a query is typed; null when not searching. */
    val searchResults: StateFlow<List<FeedItemRow>?> = _query
        .debounce { if (it.isBlank()) 0 else SEARCH_DEBOUNCE_MS }
        .mapLatest { q -> if (q.isBlank()) null else gateway.search(q) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private var opening = false

    private val _fetchingItemId = MutableStateFlow<Long?>(null)

    /** The item whose article is being fetched from its page before it opens, if any. */
    val fetchingItemId: StateFlow<Long?> = _fetchingItemId.asStateFlow()
    private var refreshedOnOpen = false

    /**
     * Opening the tab refreshes feeds not fetched within the background interval (docs/feeds.md
     * §5.1), once per ViewModel. Pull-to-refresh still fetches every feed.
     */
    fun onShown() {
        if (refreshedOnOpen) return
        refreshedOnOpen = true
        viewModelScope.launch {
            if (gateway.observeFeeds().first().isNotEmpty()) runCatching { gateway.refreshStale() }
        }
    }

    /** The list is on screen, or is leaving it: clears the tab's dot (docs/feeds.md §9). */
    fun onListSeen() = gateway.markListSeen()

    /** Pull-to-refresh. Ignored while a refresh (the tab's own, or the scheduled one) is running. */
    fun refresh() {
        if (refreshing.value) return
        viewModelScope.launch {
            val event = try {
                val summary = gateway.refreshAll()
                FeedsEvent.Refreshed(summary.newItems, summary.failed.size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FeedsEvent.Refreshed(0, 0, error = true)
            }
            events.send(event)
        }
    }

    fun setRead(read: ReadFilter) = setFilter(_filter.value.copy(read = read))

    /** Selecting the selected folder again shows everything. */
    fun selectFolder(folderId: Long?) =
        setFilter(_filter.value.copy(folderId = folderId.takeIf { it != _filter.value.folderId }, feedId = null))

    fun selectFeed(feedId: Long?) =
        setFilter(_filter.value.copy(feedId = feedId.takeIf { it != _filter.value.feedId }, folderId = null))

    private fun setFilter(next: ItemFilter) {
        if (next == _filter.value) return
        limit.value = PAGE
        _filter.value = next
    }

    fun loadMore() {
        if (!items.value.canLoadMore) return
        val shown = items.value.items?.size ?: return
        if (shown >= limit.value) limit.update { it + PAGE }
    }

    fun setQuery(text: String) {
        _query.value = text
    }

    fun open(itemId: Long) {
        if (opening) return
        opening = true
        // The list on screen: search results while searching, else the current filter's items.
        readingQueue.remember((searchResults.value ?: items.value.items).orEmpty().map { it.id })
        viewModelScope.launch {
            try {
                val target = opener.open(itemId, onFetchingFullText = { _fetchingItemId.value = itemId })
                events.send(FeedsEvent.Open(itemId, target))
            } finally {
                _fetchingItemId.value = null
                opening = false
            }
        }
    }

    /** Left swipe: read ↔ unread. */
    fun toggleRead(item: FeedItemRow) {
        viewModelScope.launch {
            if (item.seenAt == null) {
                gateway.markSeen(listOf(item.id))
                events.send(FeedsEvent.MarkedRead(item.id))
            } else {
                gateway.markUnseen(listOf(item.id))
            }
        }
    }

    fun undoMarkRead(itemId: Long) {
        viewModelScope.launch { gateway.markUnseen(listOf(itemId)) }
    }

    /** 「标记以上已读」 in the current list. */
    fun markAboveRead(itemId: Long) {
        viewModelScope.launch {
            val count = gateway.markAboveSeen(itemId, _filter.value)
            events.send(FeedsEvent.MarkedMany(count))
        }
    }

    /** 「全部标为已读」 within the current folder / feed chip. */
    fun markAllRead() {
        viewModelScope.launch {
            val count = gateway.markAllSeen(_filter.value)
            events.send(FeedsEvent.MarkedMany(count))
        }
    }

    /** Long press → 「退订」, after the screen's confirmation. */
    fun unsubscribe(feedId: Long, feedTitle: String) {
        viewModelScope.launch {
            gateway.unsubscribe(feedId)
            // The chips would otherwise filter by a feed that no longer exists.
            if (_filter.value.feedId == feedId) setFilter(_filter.value.copy(feedId = null))
            events.send(FeedsEvent.Unsubscribed(feedTitle))
        }
    }

    /** Right swipe: 收进书架 in the background; the item remembers its book. */
    fun saveToShelf(itemId: Long) {
        viewModelScope.launch {
            val item = gateway.item(itemId)
            val url = item?.url?.takeIf { it.isNotBlank() }
            if (item == null || url == null) {
                events.send(FeedsEvent.SaveFailed(SaveFailure.INVALID_URL))
                return@launch
            }
            item.savedBookId?.let { saved ->
                if (gateway.bookExists(saved)) {
                    events.send(FeedsEvent.Saved(saved, alreadyExisted = true))
                    return@launch
                }
            }
            val fallback = ArticleOpener.fallbackContent(item, gateway.feed(item.feedId))
            when (val result = gateway.saveInBackground(url, fallback).await()) {
                is SaveResult.Saved -> {
                    gateway.setSavedBook(itemId, result.bookId)
                    if (item.seenAt == null) gateway.markSeen(listOf(itemId))
                    events.send(FeedsEvent.Saved(result.bookId, result.alreadyExisted))
                }
                is SaveResult.Failed -> events.send(FeedsEvent.SaveFailed(result.reason))
            }
        }
    }

    companion object {
        const val PAGE = 50
        private const val SEARCH_DEBOUNCE_MS = 250L
    }
}

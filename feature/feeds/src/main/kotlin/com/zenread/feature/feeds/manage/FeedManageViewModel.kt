package com.zenread.feature.feeds.manage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.feeds.db.FeedEntity
import com.zenread.data.feeds.db.FeedFolderEntity
import com.zenread.data.feeds.repo.FeedSummary
import com.zenread.data.feeds.work.RefreshOutcome
import com.zenread.feature.feeds.data.FeedActivity
import com.zenread.feature.feeds.data.FeedsGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A folder and its feeds; [folder] null is 「未分组」. A feed in several folders is listed in each. */
data class FeedGroup(val folder: FeedFolderEntity?, val feeds: List<FeedSummary>) {
    val unreadCount: Int get() = feeds.sumOf { it.unreadCount }
}

object FeedGrouping {
    /** Folders in their order (empty ones too), then the feeds that are in no folder. Feeds by title. */
    fun group(feeds: List<FeedSummary>, folders: List<FeedFolderEntity>): List<FeedGroup> {
        val sorted = feeds.sortedBy { it.feed.title.lowercase() }
        val groups = folders.sortedWith(compareBy({ it.sortOrder }, { it.id })).map { folder ->
            FeedGroup(folder, sorted.filter { folder.id in it.folderIds })
        }
        val loose = sorted.filter { it.folderIds.isEmpty() || it.folderIds.none { id -> folders.any { f -> f.id == id } } }
        return if (loose.isEmpty()) groups else groups + FeedGroup(null, loose)
    }

    /** Folder ids with [folderId] moved one place up (-1) or down (+1). */
    fun move(folders: List<FeedFolderEntity>, folderId: Long, by: Int): List<Long> {
        val ids = folders.sortedWith(compareBy({ it.sortOrder }, { it.id })).map { it.id }.toMutableList()
        val from = ids.indexOf(folderId)
        if (from < 0) return ids
        val to = (from + by).coerceIn(0, ids.lastIndex)
        ids.add(to, ids.removeAt(from))
        return ids
    }
}

sealed interface FeedManageEvent {
    /** A retry finished: [stillFailing] of the [tried] feeds still fail. */
    data class Retried(val tried: Int, val stillFailing: Int) : FeedManageEvent

    data class Unsubscribed(val count: Int) : FeedManageEvent
}

@HiltViewModel
class FeedManageViewModel @Inject constructor(
    private val gateway: FeedsGateway,
) : ViewModel() {
    private val folderList: StateFlow<List<FeedFolderEntity>> = gateway.observeFolders()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val groups: StateFlow<List<FeedGroup>?> = combine(gateway.observeFeeds(), gateway.observeFolders(), FeedGrouping::group)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Feeds whose last refresh failed, by title. */
    val failing: StateFlow<List<FeedSummary>> = gateway.observeFeeds()
        .map { feeds -> feeds.filter { it.hasError }.sortedBy { it.feed.title.lowercase() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _failingOnly = MutableStateFlow(false)

    /** The 「失败」 filter: only failing feeds, with 「全部重试」 and 「全部退订」. */
    val failingOnly: StateFlow<Boolean> = _failingOnly.asStateFlow()

    private val _retrying = MutableStateFlow<Set<Long>>(emptySet())

    /** Feeds being retried now; their retry buttons are disabled. */
    val retrying: StateFlow<Set<Long>> = _retrying.asStateFlow()

    /** Background refresh or full-text progress, for the progress line. */
    val activity: StateFlow<FeedActivity?> = gateway.observeActivity()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val events = Channel<FeedManageEvent>(Channel.BUFFERED)
    val eventFlow: Flow<FeedManageEvent> = events.receiveAsFlow()

    private var filterInitialized = false

    /** The screen was opened from the failing-feeds banner: start on the 「失败」 filter, once. */
    fun initFilter(failingOnly: Boolean) {
        if (filterInitialized) return
        filterInitialized = true
        _failingOnly.value = failingOnly
    }

    fun setFailingOnly(enabled: Boolean) {
        _failingOnly.value = enabled
    }

    /** Refreshes [feedIds] now and reports how many still fail. Already retrying ones are left out. */
    fun retry(feedIds: Collection<Long>) {
        val ids = feedIds.toSet() - _retrying.value
        if (ids.isEmpty()) return
        _retrying.update { it + ids }
        viewModelScope.launch {
            val event = try {
                val summary = gateway.refresh(ids)
                val ok = summary.results.count { it.outcome == RefreshOutcome.UPDATED || it.outcome == RefreshOutcome.NOT_MODIFIED }
                FeedManageEvent.Retried(tried = ids.size, stillFailing = ids.size - ok)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FeedManageEvent.Retried(tried = ids.size, stillFailing = ids.size)
            } finally {
                _retrying.update { it - ids }
            }
            events.send(event)
        }
    }

    fun retryAllFailing() = retry(failing.value.map { it.feed.id })

    /** Unsubscribes every failing feed; the list's own confirmation comes first. */
    fun unsubscribeAllFailing() {
        val ids = failing.value.map { it.feed.id }
        if (ids.isEmpty()) return
        viewModelScope.launch {
            gateway.unsubscribe(ids)
            _failingOnly.value = false
            events.send(FeedManageEvent.Unsubscribed(ids.size))
        }
    }

    fun createFolder(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch { gateway.createFolder(name) }
    }

    fun renameFolder(folderId: Long, name: String) {
        viewModelScope.launch { gateway.renameFolder(folderId, name) }
    }

    fun deleteFolder(folderId: Long) {
        viewModelScope.launch { gateway.deleteFolder(folderId) }
    }

    fun moveFolder(folderId: Long, by: Int) {
        viewModelScope.launch { gateway.reorderFolders(FeedGrouping.move(folderList.value, folderId, by)) }
    }
}

/** One subscription's page. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class FeedDetailViewModel @Inject constructor(
    private val gateway: FeedsGateway,
) : ViewModel() {
    private val feedId = MutableStateFlow<Long?>(null)

    /** Null while loading; [FeedDetail.feed] null once unsubscribed. */
    val detail: StateFlow<FeedDetail?> = feedId.filterNotNull()
        .flatMapLatest { id -> combine(gateway.observeFeed(id), gateway.observeFeeds(), gateway.observeFolders()) { feed, all, folders -> FeedDetail(feed, all.firstOrNull { it.feed.id == id }?.folderIds.orEmpty(), folders) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun bind(id: Long) {
        feedId.value = id
    }

    private fun withId(block: suspend (Long) -> Unit) {
        val id = feedId.value ?: return
        viewModelScope.launch { block(id) }
    }

    fun rename(title: String) = withId { gateway.rename(it, title) }

    fun setFullText(enabled: Boolean) = withId { gateway.setFullText(it, enabled) }

    fun toggleFolder(folderId: Long) = withId { id ->
        val current = detail.value?.folderIds.orEmpty()
        gateway.setFeedFolders(id, if (folderId in current) current - folderId else current + folderId)
    }

    fun createFolder(name: String) = withId { id ->
        val folderId = gateway.createFolder(name)
        gateway.setFeedFolders(id, detail.value?.folderIds.orEmpty() + folderId)
    }

    fun unsubscribe(onDone: () -> Unit) = withId {
        gateway.unsubscribe(it)
        onDone()
    }
}

data class FeedDetail(val feed: FeedEntity?, val folderIds: Set<Long>, val folders: List<FeedFolderEntity>)

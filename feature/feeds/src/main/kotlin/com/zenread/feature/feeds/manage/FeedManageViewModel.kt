package com.zenread.feature.feeds.manage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.feeds.db.FeedEntity
import com.zenread.data.feeds.db.FeedFolderEntity
import com.zenread.data.feeds.repo.FeedSummary
import com.zenread.feature.feeds.data.FeedsGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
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

@HiltViewModel
class FeedManageViewModel @Inject constructor(
    private val gateway: FeedsGateway,
) : ViewModel() {
    private val folderList: StateFlow<List<FeedFolderEntity>> = gateway.observeFolders()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val groups: StateFlow<List<FeedGroup>?> = combine(gateway.observeFeeds(), gateway.observeFolders(), FeedGrouping::group)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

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

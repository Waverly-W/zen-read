package com.zenread.feature.feeds.testing

import com.zenread.core.model.ArticlePreview
import com.zenread.data.feeds.db.FeedEntity
import com.zenread.data.feeds.db.FeedFolderEntity
import com.zenread.data.feeds.db.FeedItemEntity
import com.zenread.data.feeds.db.FeedItemRow
import com.zenread.data.feeds.db.FullTextStatus
import com.zenread.data.feeds.discovery.DiscoveryResult
import com.zenread.data.feeds.discovery.FeedCandidate
import com.zenread.data.feeds.repo.FeedSummary
import com.zenread.data.feeds.repo.ItemFilter
import com.zenread.data.feeds.repo.OpmlImportResult
import com.zenread.data.feeds.save.FallbackContent
import com.zenread.data.feeds.save.SaveResult
import com.zenread.data.feeds.settings.FeedSettings
import com.zenread.data.feeds.work.RefreshSummary
import com.zenread.feature.feeds.data.FeedsGateway
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

/** In-memory [FeedsGateway] that records what the ViewModels asked for. */
class FakeFeedsGateway : FeedsGateway {
    val feeds = MutableStateFlow<List<FeedSummary>>(emptyList())
    val folders = MutableStateFlow<List<FeedFolderEntity>>(emptyList())
    val rows = MutableStateFlow<List<FeedItemRow>>(emptyList())
    val items = HashMap<Long, FeedItemEntity>()
    val feedEntities = HashMap<Long, FeedEntity>()
    val existingBooks = HashSet<Long>()
    val settingsFlow = MutableStateFlow(FeedSettings())

    val itemQueries = mutableListOf<Pair<ItemFilter, Int>>()
    val seen = mutableListOf<Long>()
    val unseen = mutableListOf<Long>()
    val markAbove = mutableListOf<Pair<Long, ItemFilter>>()
    val markAll = mutableListOf<ItemFilter>()
    val savedBooks = mutableListOf<Pair<Long, Long?>>()
    val previewsBuilt = mutableListOf<Triple<String, FallbackContent, Long>>()
    val finds = mutableListOf<String>()
    val subscribed = mutableListOf<Pair<FeedCandidate, Collection<Long>>>()
    val backgroundRefreshes = mutableListOf<Collection<Long>>()
    var refreshAllCalls = 0
    var findResult: DiscoveryResult = DiscoveryResult.NotFound
    var saveResult: SaveResult = SaveResult.Saved(99, alreadyExisted = false)
    var previewDir: String = "/cache/feeds"

    override fun observeFeeds(): Flow<List<FeedSummary>> = feeds
    override fun observeFolders(): Flow<List<FeedFolderEntity>> = folders
    override fun observeItems(filter: ItemFilter, limit: Int): Flow<List<FeedItemRow>> {
        itemQueries += filter to limit
        return rows.map { it.take(limit) }
    }
    val hasNew = MutableStateFlow(false)
    var listSeenCalls = 0
    override fun observeHasNew(): Flow<Boolean> = hasNew
    override fun markListSeen() {
        listSeenCalls++
        hasNew.value = false
    }

    val refreshingFlow = MutableStateFlow(false)
    override val isRefreshing: StateFlow<Boolean> get() = refreshingFlow
    val activity = MutableStateFlow<com.zenread.feature.feeds.data.FeedActivity?>(null)
    override fun observeActivity(): Flow<com.zenread.feature.feeds.data.FeedActivity?> = activity
    var refreshSummary = RefreshSummary(emptyList())
    var refreshError: Exception? = null
    override suspend fun refreshAll(): RefreshSummary {
        refreshAllCalls++
        refreshError?.let { throw it }
        return refreshSummary
    }
    var refreshStaleCalls = 0
    override suspend fun refreshStale(): RefreshSummary {
        refreshStaleCalls++
        return refreshSummary
    }
    val refreshed = mutableListOf<Collection<Long>>()
    var refreshIdsSummary = RefreshSummary(emptyList())
    override suspend fun refresh(feedIds: Collection<Long>): RefreshSummary {
        refreshed += feedIds
        return refreshIdsSummary
    }
    override fun refreshInBackground(feedIds: Collection<Long>) {
        backgroundRefreshes += feedIds
    }
    override suspend fun search(query: String): List<FeedItemRow> = rows.value.filter { query in it.title }
    override suspend fun item(itemId: Long) = items[itemId]
    override suspend fun feed(feedId: Long) = feedEntities[feedId]
    override suspend fun markSeen(itemIds: Collection<Long>) {
        seen += itemIds
        itemIds.forEach { id -> items[id]?.let { items[id] = it.copy(seenAt = 1) } }
    }
    override suspend fun markUnseen(itemIds: Collection<Long>) {
        unseen += itemIds
    }
    override suspend fun markAboveSeen(itemId: Long, filter: ItemFilter): Int {
        markAbove += itemId to filter
        return 3
    }
    override suspend fun markAllSeen(filter: ItemFilter): Int {
        markAll += filter
        return 7
    }
    override suspend fun setSavedBook(itemId: Long, bookId: Long?) {
        savedBooks += itemId to bookId
        items[itemId]?.let { items[itemId] = it.copy(savedBookId = bookId) }
    }
    override suspend fun bookExists(bookId: Long) = bookId in existingBooks
    /** Item id → extracted HTML that [extractFullText] writes into the item; absent = no article. */
    val fullTexts = HashMap<Long, String>()
    val fullTextRequests = mutableListOf<Long>()
    var fullTextDelayMillis = 0L
    override suspend fun extractFullText(itemId: Long): Boolean {
        fullTextRequests += itemId
        if (fullTextDelayMillis > 0) delay(fullTextDelayMillis)
        val html = fullTexts[itemId] ?: return false
        items[itemId]?.let { items[itemId] = it.copy(contentHtml = html, textLength = html.length, fullTextStatus = FullTextStatus.DONE) }
        return true
    }
    override suspend fun buildPreview(url: String, content: FallbackContent, feedItemId: Long): ArticlePreview {
        previewsBuilt += Triple(url, content, feedItemId)
        return ArticlePreview(url = url, filePath = "$previewDir/$feedItemId-${previewsBuilt.size}.epub", title = content.title.orEmpty(), feedItemId = feedItemId)
    }
    override fun saveInBackground(url: String, fallback: FallbackContent?): Deferred<SaveResult> = CompletableDeferred(saveResult)
    override fun observeFeed(feedId: Long): Flow<FeedEntity?> = feeds.map { list -> list.firstOrNull { it.feed.id == feedId }?.feed }
    override suspend fun find(input: String): DiscoveryResult {
        finds += input
        return findResult
    }
    override suspend fun subscribe(candidate: FeedCandidate, folderIds: Collection<Long>): Long {
        subscribed += candidate to folderIds
        return 42
    }
    val unsubscribed = mutableListOf<Long>()
    override suspend fun unsubscribe(feedId: Long) {
        unsubscribed += feedId
    }
    override suspend fun unsubscribe(feedIds: Collection<Long>) {
        unsubscribed += feedIds
    }
    override suspend fun rename(feedId: Long, title: String) = Unit
    override suspend fun setFullText(feedId: Long, enabled: Boolean) = Unit
    override suspend fun setFeedFolders(feedId: Long, folderIds: Collection<Long>) = Unit
    override suspend fun createFolder(name: String): Long = 500
    override suspend fun renameFolder(folderId: Long, name: String) = Unit
    override suspend fun deleteFolder(folderId: Long) = Unit
    val reorders = mutableListOf<List<Long>>()
    override suspend fun reorderFolders(folderIds: List<Long>) {
        reorders += folderIds
    }
    override suspend fun importOpml(bytes: ByteArray) = OpmlImportResult(emptyList(), 0, emptyList())
    override suspend fun exportOpml() = ""
    override val settings: Flow<FeedSettings> = settingsFlow
    override suspend fun setRefreshIntervalHours(hours: Int) = Unit
    override suspend fun setWifiOnly(enabled: Boolean) = Unit
    override suspend fun setSeenRetentionDays(days: Int) = Unit
    override suspend fun setUnseenRetentionDays(days: Int) = Unit
    override suspend fun setMaxItemsPerFeed(count: Int) = Unit
    override suspend fun setRssHubInstance(url: String) = 0
}

fun feedEntity(id: Long, title: String = "Feed $id", url: String = "https://example.com/$id.xml") =
    FeedEntity(id = id, url = url, title = title, createdAt = 0, updatedAt = 0)

fun itemEntity(
    id: Long,
    feedId: Long = 1,
    url: String? = "https://example.com/post/$id",
    contentHtml: String? = "<p>Body $id</p>",
    summary: String? = "Summary $id",
    seenAt: Long? = null,
    savedBookId: Long? = null,
    textLength: Int = (contentHtml ?: summary)?.length ?: 0,
    fullTextStatus: Int = FullTextStatus.NONE,
) = FeedItemEntity(
    id = id,
    feedId = feedId,
    guid = "g$id",
    url = url,
    title = "Title $id",
    author = "Author",
    summary = summary,
    contentHtml = contentHtml,
    imageUrl = null,
    publishedAt = 1_000L * id,
    publishedAtFromFeed = true,
    fetchedAt = 0,
    seenAt = seenAt,
    savedBookId = savedBookId,
    textLength = textLength,
    fullTextStatus = fullTextStatus,
)

fun row(id: Long, feedId: Long = 1, seenAt: Long? = null) = FeedItemRow(
    id = id,
    feedId = feedId,
    feedTitle = "Feed $feedId",
    feedIconUrl = null,
    url = "https://example.com/post/$id",
    title = "Title $id",
    author = null,
    summary = null,
    imageUrl = null,
    publishedAt = 1_000L * id,
    seenAt = seenAt,
    savedBookId = null,
    fullTextStatus = 0,
    aiSummary = null,
)

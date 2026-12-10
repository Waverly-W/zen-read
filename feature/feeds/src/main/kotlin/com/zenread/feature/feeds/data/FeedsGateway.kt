package com.zenread.feature.feeds.data

import android.util.Log
import com.zenread.core.common.ApplicationScope
import com.zenread.core.model.ArticlePreview
import com.zenread.data.feeds.db.FeedEntity
import com.zenread.data.feeds.db.FeedFolderEntity
import com.zenread.data.feeds.db.FeedItemEntity
import com.zenread.data.feeds.db.FeedItemRow
import com.zenread.data.feeds.discovery.DiscoveryResult
import com.zenread.data.feeds.discovery.FeedCandidate
import com.zenread.data.feeds.discovery.FeedFinder
import com.zenread.data.feeds.repo.FeedRepository
import com.zenread.data.feeds.repo.FeedSummary
import com.zenread.data.feeds.repo.ItemFilter
import com.zenread.data.feeds.repo.OpmlImportResult
import com.zenread.data.feeds.rsshub.RssHubInstanceChanger
import com.zenread.data.feeds.save.ArticleSaver
import com.zenread.data.feeds.save.BackgroundArticleSaver
import com.zenread.data.feeds.save.FallbackContent
import com.zenread.data.feeds.save.SaveResult
import com.zenread.data.feeds.settings.FeedSettings
import com.zenread.data.feeds.settings.FeedSettingsRepository
import com.zenread.data.feeds.work.FeedRefresher
import com.zenread.data.feeds.work.RefreshSummary
import com.zenread.data.library.BookRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest

/**
 * What runs in the background, for the progress line on the feeds screens (docs/feeds.md §9):
 * [done] of [total] feeds downloaded, or articles of 「抓取全文」 feeds extracted.
 */
sealed interface FeedActivity {
    val done: Int
    val total: Int

    data class Refreshing(override val done: Int, override val total: Int) : FeedActivity

    data class FetchingFullText(override val done: Int, override val total: Int) : FeedActivity
}

/**
 * Everything the feeds screens use from `data:feeds` and `data:library`, in one interface so the
 * ViewModels can be tested on the JVM with a fake (the data classes have internal constructors).
 * [DefaultFeedsGateway] only forwards.
 */
interface FeedsGateway {
    // ---- list ----
    fun observeFeeds(): Flow<List<FeedSummary>>
    fun observeFolders(): Flow<List<FeedFolderEntity>>
    fun observeItems(filter: ItemFilter, limit: Int): Flow<List<FeedItemRow>>

    /** Unread items arrived since the list was last on screen: the tab's dot (docs/feeds.md §9). */
    fun observeHasNew(): Flow<Boolean>

    /** The list is on screen, or was until now: what has arrived so far is no longer new. */
    fun markListSeen()
    val isRefreshing: StateFlow<Boolean>

    /** The running refresh, else the running full-text batch, else null. */
    fun observeActivity(): Flow<FeedActivity?>
    suspend fun refreshAll(): RefreshSummary

    /** Opening the tab: feeds not fetched within the background refresh interval, and failing ones. */
    suspend fun refreshStale(): RefreshSummary
    suspend fun refresh(feedIds: Collection<Long>): RefreshSummary

    /** Refreshes [feedIds] in the application scope, so leaving the screen does not stop it. */
    fun refreshInBackground(feedIds: Collection<Long>)
    suspend fun search(query: String): List<FeedItemRow>
    suspend fun item(itemId: Long): FeedItemEntity?
    suspend fun feed(feedId: Long): FeedEntity?
    suspend fun markSeen(itemIds: Collection<Long>)
    suspend fun markUnseen(itemIds: Collection<Long>)
    suspend fun markAboveSeen(itemId: Long, filter: ItemFilter): Int
    suspend fun markAllSeen(filter: ItemFilter): Int
    suspend fun setSavedBook(itemId: Long, bookId: Long?)

    // ---- articles ----
    /** Whether the shelf still has this book (it may have been deleted since it was saved). */
    suspend fun bookExists(bookId: Long): Boolean
    suspend fun buildPreview(url: String, content: FallbackContent, feedItemId: Long): ArticlePreview

    /** Extracts the item's article from its page now; true when the item then holds it. */
    suspend fun extractFullText(itemId: Long): Boolean
    fun saveInBackground(url: String, fallback: FallbackContent?): Deferred<SaveResult>

    // ---- subscriptions ----
    fun observeFeed(feedId: Long): Flow<FeedEntity?>
    suspend fun find(input: String): DiscoveryResult
    suspend fun subscribe(candidate: FeedCandidate, folderIds: Collection<Long>): Long
    suspend fun unsubscribe(feedId: Long)
    suspend fun unsubscribe(feedIds: Collection<Long>)
    suspend fun rename(feedId: Long, title: String)
    suspend fun setFullText(feedId: Long, enabled: Boolean)
    suspend fun setFeedFolders(feedId: Long, folderIds: Collection<Long>)
    suspend fun createFolder(name: String): Long
    suspend fun renameFolder(folderId: Long, name: String)
    suspend fun deleteFolder(folderId: Long)
    suspend fun reorderFolders(folderIds: List<Long>)
    suspend fun importOpml(bytes: ByteArray): OpmlImportResult
    suspend fun exportOpml(): String

    // ---- settings ----
    val settings: Flow<FeedSettings>
    suspend fun setRefreshIntervalHours(hours: Int)
    suspend fun setWifiOnly(enabled: Boolean)
    suspend fun setSeenRetentionDays(days: Int)
    suspend fun setUnseenRetentionDays(days: Int)
    suspend fun setMaxItemsPerFeed(count: Int)

    /** Returns how many subscriptions were moved to the new instance. */
    suspend fun setRssHubInstance(url: String): Int
}

@Singleton
internal class DefaultFeedsGateway @Inject constructor(
    private val repository: FeedRepository,
    private val refresher: FeedRefresher,
    private val finder: FeedFinder,
    private val saver: ArticleSaver,
    private val background: BackgroundArticleSaver,
    private val books: BookRepository,
    private val settingsRepository: FeedSettingsRepository,
    private val rssHub: RssHubInstanceChanger,
    @ApplicationScope private val scope: CoroutineScope,
) : FeedsGateway {
    override fun observeFeeds() = repository.observeFeeds()
    override fun observeFolders() = repository.observeFolders()
    override fun observeItems(filter: ItemFilter, limit: Int) = repository.observeItems(filter, limit)

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeHasNew(): Flow<Boolean> =
        settingsRepository.listSeenAt.flatMapLatest(repository::observeHasUnreadSince).distinctUntilChanged()

    override fun markListSeen() {
        val now = repository.now()
        scope.launch { settingsRepository.setListSeenAt(now) }
    }
    override val isRefreshing: StateFlow<Boolean> get() = refresher.isRefreshing
    override fun observeActivity(): Flow<FeedActivity?> =
        combine(refresher.refreshProgress, refresher.fullTextProgress) { refresh, fullText ->
            refresh?.let { FeedActivity.Refreshing(it.done, it.total) }
                ?: fullText?.let { FeedActivity.FetchingFullText(it.done, it.total) }
        }.distinctUntilChanged()
    override suspend fun refreshAll() = refresher.refreshAll(manual = true).also { extractInBackground() }
    override suspend fun refreshStale(): RefreshSummary {
        val hours = settingsRepository.settings.first().refreshIntervalHours
        return refresher.refreshStale(hours * FeedRefresher.HOUR_MILLIS).also { extractInBackground() }
    }
    override suspend fun refresh(feedIds: Collection<Long>) = refresher.refresh(feedIds).also { extractInBackground() }
    override fun refreshInBackground(feedIds: Collection<Long>) {
        if (feedIds.isEmpty()) return
        scope.launch {
            runCatching { refresher.refresh(feedIds) }
            extractInBackground()
        }
    }

    /** Full text of 「抓取全文」 feeds after a refresh, without holding up its caller or spinner. */
    private fun extractInBackground() {
        scope.launch {
            try {
                refresher.extractPendingOnUnmetered()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ZenFeeds", "Full-text extraction failed", e)
            }
        }
    }
    override suspend fun search(query: String) = repository.search(query)
    override suspend fun item(itemId: Long) = repository.item(itemId)
    override suspend fun feed(feedId: Long) = repository.feed(feedId)
    override suspend fun markSeen(itemIds: Collection<Long>) {
        repository.markSeen(itemIds)
    }
    override suspend fun markUnseen(itemIds: Collection<Long>) {
        repository.markUnseen(itemIds)
    }
    override suspend fun markAboveSeen(itemId: Long, filter: ItemFilter) = repository.markAboveSeen(itemId, filter)
    override suspend fun markAllSeen(filter: ItemFilter) = repository.markAllSeen(filter)
    override suspend fun setSavedBook(itemId: Long, bookId: Long?) {
        repository.setSavedBook(itemId, bookId)
    }

    override suspend fun bookExists(bookId: Long) = books.getBook(bookId) != null
    override suspend fun buildPreview(url: String, content: FallbackContent, feedItemId: Long) =
        saver.buildPreview(url, content, feedItemId)
    override suspend fun extractFullText(itemId: Long) = refresher.extractNow(itemId)
    override fun saveInBackground(url: String, fallback: FallbackContent?) = background.save(url, fallback)

    override fun observeFeed(feedId: Long) = repository.observeFeed(feedId)
    override suspend fun find(input: String) = finder.find(input)
    override suspend fun subscribe(candidate: FeedCandidate, folderIds: Collection<Long>) =
        repository.subscribe(candidate, folderIds = folderIds)
    override suspend fun unsubscribe(feedId: Long) = repository.unsubscribe(feedId)
    override suspend fun unsubscribe(feedIds: Collection<Long>) = feedIds.forEach { repository.unsubscribe(it) }
    override suspend fun rename(feedId: Long, title: String) = repository.rename(feedId, title)
    override suspend fun setFullText(feedId: Long, enabled: Boolean) = repository.setFullText(feedId, enabled)
    override suspend fun setFeedFolders(feedId: Long, folderIds: Collection<Long>) = repository.setFeedFolders(feedId, folderIds)
    override suspend fun createFolder(name: String) = repository.createFolder(name)
    override suspend fun renameFolder(folderId: Long, name: String) = repository.renameFolder(folderId, name)
    override suspend fun deleteFolder(folderId: Long) = repository.deleteFolder(folderId)
    override suspend fun reorderFolders(folderIds: List<Long>) = repository.reorderFolders(folderIds)
    override suspend fun importOpml(bytes: ByteArray) = repository.importOpml(bytes)
    override suspend fun exportOpml() = repository.exportOpml()

    override val settings: Flow<FeedSettings> get() = settingsRepository.settings
    override suspend fun setRefreshIntervalHours(hours: Int) = settingsRepository.setRefreshIntervalHours(hours)
    override suspend fun setWifiOnly(enabled: Boolean) = settingsRepository.setWifiOnly(enabled)
    override suspend fun setSeenRetentionDays(days: Int) = settingsRepository.setSeenRetentionDays(days)
    override suspend fun setUnseenRetentionDays(days: Int) = settingsRepository.setUnseenRetentionDays(days)
    override suspend fun setMaxItemsPerFeed(count: Int) = settingsRepository.setMaxItemsPerFeed(count)
    override suspend fun setRssHubInstance(url: String) = rssHub.setInstance(url)
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class FeedsGatewayModule {
    @Binds
    abstract fun gateway(impl: DefaultFeedsGateway): FeedsGateway
}

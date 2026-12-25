package com.zenread.data.feeds.repo

import com.zenread.data.feeds.db.FeedEntity
import com.zenread.data.feeds.db.FeedFolderEntity
import com.zenread.data.feeds.db.FeedFolderLinkEntity
import com.zenread.data.feeds.db.FeedItemEntity
import com.zenread.data.feeds.db.FeedItemRow
import com.zenread.data.feeds.db.FeedStore
import com.zenread.data.feeds.db.FeedSyncIds
import com.zenread.data.feeds.db.FeedTombstoneEntity
import com.zenread.data.feeds.discovery.FeedCandidate
import com.zenread.data.feeds.opml.Opml
import com.zenread.data.feeds.opml.OpmlDocument
import com.zenread.data.feeds.opml.OpmlOutline
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 「未读 / 已读」 (docs/feeds.md §9). */
enum class ReadFilter { UNREAD, READ }

/** What the item list shows: read state plus an optional folder or feed chip. */
data class ItemFilter(
    val read: ReadFilter = ReadFilter.UNREAD,
    val folderId: Long? = null,
    val feedId: Long? = null,
)

/** A feed for the subscription list: its folders and unread count. Errors are on [feed]. */
data class FeedSummary(
    val feed: FeedEntity,
    val folderIds: Set<Long>,
    val unreadCount: Int,
) {
    val hasError: Boolean get() = feed.errorCount > 0
}

data class OpmlImportResult(
    /** Feeds added by this import, in file order; refresh them with `FeedRefresher.refresh(ids)`. */
    val added: List<Long>,
    /** Entries already subscribed (their OPML folders are still added). */
    val alreadySubscribed: Int,
    val failed: List<OpmlImportFailure>,
)

/** An OPML entry that was skipped: [title] as written, [url] the raw `xmlUrl`. */
data class OpmlImportFailure(val title: String, val url: String, val reason: String)

/**
 * Subscriptions, folders and cached articles in `feeds.db` (docs/feeds.md §4, §9). Network work
 * (discovery, refresh) lives elsewhere: [FeedCandidate] comes from `FeedFinder`, refresh from
 * `FeedRefresher`.
 */
@Singleton
class FeedRepository internal constructor(
    private val store: FeedStore,
    private val clock: () -> Long,
) {
    @Inject
    constructor(store: FeedStore) : this(store, System::currentTimeMillis)

    private val dao get() = store.dao

    // ---- observing ----

    /** Every feed with its folders and unread count, by title. */
    fun observeFeeds(): Flow<List<FeedSummary>> =
        combine(dao.observeFeeds(), dao.observeLinks(), dao.observeUnreadCounts()) { feeds, links, counts ->
            val folders = links.groupBy({ it.feedId }, { it.folderId })
            val unread = counts.associate { it.feedId to it.count }
            feeds.map { FeedSummary(it, folders[it.id].orEmpty().toSet(), unread[it.id] ?: 0) }
        }

    fun observeFeed(feedId: Long): Flow<FeedEntity?> = dao.observeFeed(feedId)

    fun observeFolders(): Flow<List<FeedFolderEntity>> = dao.observeFolders()

    /** Unread items per feed id (feeds without unread items are absent). */
    fun observeUnreadCounts(): Flow<Map<Long, Int>> = dao.observeUnreadCounts().map { counts -> counts.associate { it.feedId to it.count } }

    /** Whether unread items arrived after [since] (docs/feeds.md §9: the 「订阅」 tab's dot). */
    fun observeHasUnreadSince(since: Long): Flow<Boolean> = dao.observeHasUnreadSince(since)

    /** The time this repository stamps on items, for comparing with [observeHasUnreadSince]. */
    fun now(): Long = clock()

    /** Whether there is any subscription. */
    fun observeHasFeeds(): Flow<Boolean> = dao.observeFeedCount().map { it > 0 }

    /**
     * Items matching [filter], newest first (`published_at DESC, id DESC`), at most [limit].
     * For the next page pass the last row as [after], or simply re-collect with a larger [limit].
     */
    fun observeItems(filter: ItemFilter, limit: Int = DEFAULT_PAGE, after: FeedItemRow? = null): Flow<List<FeedItemRow>> {
        val unseen = filter.read == ReadFilter.UNREAD
        val beforePublishedAt = after?.publishedAt
        val beforeId = after?.id ?: Long.MAX_VALUE
        return when {
            filter.feedId != null ->
                dao.observeItemsOf(filter.feedId, unseen, filter.folderId, beforePublishedAt, beforeId, limit)
            unseen -> dao.observeUnseen(filter.folderId, beforePublishedAt, beforeId, limit)
            else -> dao.observeSeen(filter.folderId, beforePublishedAt, beforeId, limit)
        }
    }

    fun observeItem(itemId: Long): Flow<FeedItemEntity?> = dao.observeItem(itemId)

    suspend fun item(itemId: Long): FeedItemEntity? = dao.item(itemId)

    suspend fun feed(feedId: Long): FeedEntity? = dao.feed(feedId)

    suspend fun feedByUrl(url: String): FeedEntity? = dao.feedByUrl(url.trim())

    /**
     * Full-text search over titles and article text (FTS5, CJK unigrams + bigrams, every term must
     * match), best match first. Falls back to a substring match on title and summary without FTS5.
     */
    suspend fun search(query: String, limit: Int = DEFAULT_PAGE): List<FeedItemRow> {
        val text = query.trim()
        if (text.isEmpty()) return emptyList()
        val ids = store.ftsSearch(text, limit) ?: return dao.searchLike(text, limit)
        if (ids.isEmpty()) return emptyList()
        val rows = dao.rows(ids).associateBy { it.id }
        return ids.mapNotNull { rows[it] }
    }

    // ---- subscriptions ----

    /**
     * Subscribes to a discovered feed and stores the items it already carries, without downloading
     * it again. [title] overrides the feed's own. Returns the feed id; an existing subscription to
     * the same address is kept (and gains [folderIds]).
     */
    suspend fun subscribe(candidate: FeedCandidate, title: String? = null, folderIds: Collection<Long> = emptyList()): Long {
        val now = clock()
        val url = candidate.url.trim()
        val existing = dao.feedByUrl(url)
        if (existing != null) {
            if (folderIds.isNotEmpty()) addToFolders(existing.id, folderIds, now)
            return existing.id
        }
        val feedId = store.transaction {
            val id = dao.insertFeed(
                FeedEntity(
                    url = url,
                    title = title?.trim()?.takeIf { it.isNotEmpty() } ?: candidate.title.ifBlank { hostOf(url) },
                    siteUrl = candidate.siteUrl ?: candidate.feed.siteUrl,
                    iconUrl = candidate.iconUrl ?: candidate.feed.iconUrl,
                    lastFetchedAt = now,
                    lastParsedAt = now,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            if (folderIds.isNotEmpty()) dao.insertLinks(folderIds.map { FeedFolderLinkEntity(id, it) })
            dao.deleteTombstone(FeedSyncIds.KIND_FEED, FeedSyncIds.feedId(url))
            id
        }
        store.mergeItems(feedId, candidate.feed.items, now, queueFullText = false)
        store.updateFullTextSuggestion(feedId)
        return feedId
    }

    /** Removes the feed with its items and folder links, and records the deletion for sync. */
    suspend fun unsubscribe(feedId: Long) {
        val now = clock()
        store.transaction {
            val feed = dao.feed(feedId) ?: return@transaction
            dao.deleteFeed(feedId)
            dao.upsertTombstone(FeedTombstoneEntity(FeedSyncIds.KIND_FEED, FeedSyncIds.feedId(feed.url), now))
        }
    }

    suspend fun rename(feedId: Long, title: String) {
        val name = title.trim()
        if (name.isEmpty()) return
        dao.renameFeed(feedId, name, clock())
    }

    /** 「抓取全文」. Turning it on queues the feed's unread items for extraction on Wi-Fi. */
    suspend fun setFullText(feedId: Long, enabled: Boolean) {
        store.transaction {
            dao.setFullText(feedId, enabled, clock())
            if (enabled) {
                dao.queueUnreadForFullText(feedId)
                dao.setSuggestFullText(feedId, false)
            }
        }
    }

    /** Per-feed AI summary switch (docs/feeds.md §10); local only. */
    suspend fun setAiSummary(feedId: Long, enabled: Boolean) = dao.setAiSummary(feedId, enabled)

    /**
     * Rewrites feed addresses with [transform] (null = leave alone), e.g. when the RSSHub instance
     * changes. Validators are cleared; the old address is tombstoned for sync. Returns how many changed.
     */
    suspend fun rewriteUrls(transform: (String) -> String?): Int {
        val now = clock()
        return store.transaction {
            var changed = 0
            for (feed in dao.feeds()) {
                val url = transform(feed.url)?.takeIf { it != feed.url } ?: continue
                if (dao.feedByUrl(url) != null) continue
                dao.updateFeed(feed.copy(url = url, etag = null, lastModified = null, nextFetchAt = 0, updatedAt = now))
                dao.upsertTombstone(FeedTombstoneEntity(FeedSyncIds.KIND_FEED, FeedSyncIds.feedId(feed.url), now))
                dao.deleteTombstone(FeedSyncIds.KIND_FEED, FeedSyncIds.feedId(url))
                changed++
            }
            changed
        }
    }

    // ---- folders ----

    /** Creates a folder at the end, or returns the existing one with the same name. */
    suspend fun createFolder(name: String): Long {
        val title = name.trim()
        require(title.isNotEmpty()) { "Folder name is empty" }
        return store.transaction { folderNamed(title, clock()) }
    }

    suspend fun renameFolder(folderId: Long, name: String) {
        val title = name.trim()
        if (title.isEmpty()) return
        store.transaction {
            val folder = dao.folder(folderId) ?: return@transaction
            if (folder.name != title) dao.updateFolder(folder.copy(name = title, updatedAt = clock()))
        }
    }

    /** Deletes the folder (its feeds stay subscribed) and records the deletion for sync. */
    suspend fun deleteFolder(folderId: Long) {
        val now = clock()
        store.transaction {
            val folder = dao.folder(folderId) ?: return@transaction
            dao.deleteFolder(folderId)
            dao.upsertTombstone(FeedTombstoneEntity(FeedSyncIds.KIND_FOLDER, folder.uuid, now))
        }
    }

    /** Folder order: [folderIds] first to last; folders not listed keep their place after them. */
    suspend fun reorderFolders(folderIds: List<Long>) {
        val now = clock()
        store.transaction {
            val byId = dao.folders().associateBy { it.id }
            val order = folderIds.filter { it in byId } + byId.keys.filter { it !in folderIds }
            order.forEachIndexed { index, id ->
                val folder = byId.getValue(id)
                if (folder.sortOrder != index) dao.updateFolder(folder.copy(sortOrder = index, updatedAt = now))
            }
        }
    }

    /** Puts the feed in exactly [folderIds]. */
    suspend fun setFeedFolders(feedId: Long, folderIds: Collection<Long>) {
        val now = clock()
        store.transaction {
            if (dao.folderIdsOf(feedId).toSet() == folderIds.toSet()) return@transaction
            dao.clearLinks(feedId)
            dao.insertLinks(folderIds.map { FeedFolderLinkEntity(feedId, it) })
            dao.touchFeed(feedId, now)
        }
    }

    suspend fun addToFolder(feedId: Long, folderId: Long) = addToFolders(feedId, listOf(folderId), clock())

    suspend fun removeFromFolder(feedId: Long, folderId: Long) {
        val now = clock()
        store.transaction {
            if (folderId !in dao.folderIdsOf(feedId)) return@transaction
            dao.deleteLink(feedId, folderId)
            dao.touchFeed(feedId, now)
        }
    }

    private suspend fun addToFolders(feedId: Long, folderIds: Collection<Long>, now: Long) {
        store.transaction {
            val missing = folderIds.toSet() - dao.folderIdsOf(feedId).toSet()
            if (missing.isEmpty()) return@transaction
            dao.insertLinks(missing.map { FeedFolderLinkEntity(feedId, it) })
            dao.touchFeed(feedId, now)
        }
    }

    private suspend fun folderNamed(name: String, now: Long): Long =
        dao.folderByName(name)?.id ?: dao.insertFolder(
            FeedFolderEntity(uuid = UUID.randomUUID().toString(), name = name, sortOrder = dao.nextFolderOrder(), updatedAt = now),
        )

    // ---- read state ----

    suspend fun markSeen(itemIds: Collection<Long>): Int =
        if (itemIds.isEmpty()) 0 else itemIds.chunked(CHUNK).sumOf { dao.markSeen(it, clock()) }

    suspend fun markUnseen(itemIds: Collection<Long>): Int =
        if (itemIds.isEmpty()) 0 else itemIds.chunked(CHUNK).sumOf { dao.markUnseen(it) }

    /**
     * 「标记以上已读」: marks every unread item listed above [itemId] in [filter]'s list (newer, or
     * equally old with a larger id). The item itself is left as it is.
     */
    suspend fun markAboveSeen(itemId: Long, filter: ItemFilter): Int {
        val item = dao.item(itemId) ?: return 0
        return dao.markAboveSeen(itemId, item.publishedAt, filter.feedId, filter.folderId, clock())
    }

    /** 「全部标为已读」 within [filter]'s folder / feed. */
    suspend fun markAllSeen(filter: ItemFilter): Int = dao.markAllSeen(filter.feedId, filter.folderId, clock())

    /** Records the shelf book an item was saved as (null clears it); saved items are never cleaned up. */
    suspend fun setSavedBook(itemId: Long, bookId: Long?) = dao.setSavedBook(itemId, bookId)

    // ---- OPML (docs/feeds.md §9) ----

    /**
     * Adds every feed of an OPML file without fetching it, keeping the file's names and folders
     * (a nested folder maps to its innermost name). Entries that are not http(s) addresses are
     * skipped and listed in the result.
     * @throws com.zenread.data.feeds.opml.OpmlParseException when the file is not OPML.
     */
    suspend fun importOpml(bytes: ByteArray): OpmlImportResult {
        val document = Opml.parse(bytes)
        val now = clock()
        val added = mutableListOf<Long>()
        val failed = mutableListOf<OpmlImportFailure>()
        val existing = HashSet<Long>()
        store.transaction {
            for (entry in document.feeds()) {
                val outline = entry.feed
                val url = outline.xmlUrl.trim()
                val httpUrl = url.toHttpUrlOrNull()
                if (httpUrl == null) {
                    failed += OpmlImportFailure(outline.name, outline.xmlUrl, "invalid url")
                    continue
                }
                val folderName = entry.folderPath.lastOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                val folderId = folderName?.let { folderNamed(it, now) }
                val feed = dao.feedByUrl(url)
                val feedId = if (feed != null) {
                    if (feed.id !in added) existing += feed.id
                    feed.id
                } else {
                    dao.insertFeed(
                        FeedEntity(
                            url = url,
                            title = outline.name.trim().ifEmpty { httpUrl.host },
                            siteUrl = outline.htmlUrl,
                            createdAt = now,
                            updatedAt = now,
                        ),
                    ).also {
                        added += it
                        dao.deleteTombstone(FeedSyncIds.KIND_FEED, FeedSyncIds.feedId(url))
                    }
                }
                if (folderId != null && folderId !in dao.folderIdsOf(feedId)) {
                    dao.insertLinks(listOf(FeedFolderLinkEntity(feedId, folderId)))
                    dao.touchFeed(feedId, now)
                }
            }
        }
        return OpmlImportResult(added, existing.size, failed)
    }

    /** OPML 2.0 of every subscription; a feed in several folders is listed under each. */
    suspend fun exportOpml(title: String = "Zen Read"): String {
        val feeds = dao.feeds()
        val folders = dao.folders()
        val links = dao.links()
        val byFolder = links.groupBy({ it.folderId }, { it.feedId })
        val inSomeFolder = links.map { it.feedId }.toSet()
        val byId = feeds.associateBy { it.id }
        fun outline(feed: FeedEntity) = OpmlOutline.Feed(title = feed.title, text = feed.title, xmlUrl = feed.url, htmlUrl = feed.siteUrl)
        val outlines = buildList {
            folders.forEach { folder ->
                val children = byFolder[folder.id].orEmpty().mapNotNull(byId::get).sortedBy { it.title.lowercase() }.map(::outline)
                if (children.isNotEmpty()) add(OpmlOutline.Folder(title = folder.name, text = folder.name, children = children))
            }
            feeds.filter { it.id !in inSomeFolder }.sortedBy { it.title.lowercase() }.forEach { add(outline(it)) }
        }
        return Opml.write(OpmlDocument(title, outlines))
    }

    private fun hostOf(url: String): String = url.toHttpUrlOrNull()?.host ?: url

    companion object {
        const val DEFAULT_PAGE = 50
        private const val CHUNK = 500
    }
}

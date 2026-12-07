package com.zenread.data.feeds.sync

import com.zenread.data.feeds.db.FeedEntity
import com.zenread.data.feeds.db.FeedFolderEntity
import com.zenread.data.feeds.db.FeedFolderLinkEntity
import com.zenread.data.feeds.db.FeedStore
import com.zenread.data.feeds.db.FeedSyncIds
import com.zenread.data.feeds.db.FeedTombstoneEntity
import com.zenread.data.sync.engine.ApplyResult
import com.zenread.data.sync.engine.SyncExtension
import com.zenread.data.sync.engine.SyncFolder
import com.zenread.data.sync.engine.SyncJson
import com.zenread.data.sync.engine.SyncMerge
import com.zenread.data.sync.engine.SyncRecord
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** `feed` record data (docs/feeds.md §11). [folders] are folder uuids, sorted. */
@Serializable
data class FeedData(
    val url: String,
    val title: String,
    val fullText: Boolean = false,
    val folders: List<String> = emptyList(),
)

/** `feedfolder` record data. */
@Serializable
data class FeedFolderData(val name: String, val order: Int = 0)

/**
 * Subscriptions and folders through the library sync (docs/feeds.md §11): `feed` (id = SHA-256 of
 * the normalized address, clock `feeds.updated_at`) and `feedfolder` (id = uuid, clock
 * `feed_folders.updated_at`), last writer wins (ARCHITECTURE §5.3). Unsubscribing and deleting a
 * folder write tombstones (`feed_tombstones`). Items, read state and AI summaries stay per device;
 * there are no files.
 */
@Singleton
class FeedsSync @Inject constructor(private val store: FeedStore) : SyncExtension {
    private val dao get() = store.dao

    override val name = "feeds"

    override val kinds = setOf(FeedSyncIds.KIND_FEED, FeedSyncIds.KIND_FOLDER)

    /** Only synced values count: a refresh rewrites `feeds` rows without changing any of them. */
    override val changes: Flow<Unit> =
        store.db.invalidationTracker.createFlow("feeds", "feed_folders", "feed_folder_links", "feed_tombstones", emitInitialState = true)
            .map { dao.syncFingerprint() }
            .distinctUntilChanged()
            .drop(1)
            .map { }

    override suspend fun snapshot(device: String): List<SyncRecord> = store.transaction {
        val folders = dao.folders()
        val uuidById = folders.associate { it.id to it.uuid }
        val links = dao.links().groupBy({ it.feedId }, { it.folderId })
        val live = HashSet<Pair<String, String>>()
        val records = mutableListOf<SyncRecord>()
        folders.forEach { folder ->
            live += FeedSyncIds.KIND_FOLDER to folder.uuid
            records += folder.record(device)
        }
        dao.feeds()
            .map { feed -> feed.record(links[feed.id].orEmpty().mapNotNull(uuidById::get), device) }
            .groupBy { it.id }
            .values
            .forEach { sameId ->
                val winner = sameId.maxWith { a, b -> SyncMerge.compare(a, b) }
                live += FeedSyncIds.KIND_FEED to winner.id
                records += winner
            }
        dao.tombstones().forEach { tombstone ->
            if ((tombstone.kind to tombstone.syncId) in live) {
                dao.deleteTombstone(tombstone.kind, tombstone.syncId)
            } else {
                records += SyncRecord(tombstone.kind, tombstone.syncId, tombstone.deletedAt, device, deleted = true)
            }
        }
        records
    }

    override suspend fun apply(records: List<SyncRecord>, device: String): ApplyResult {
        var applied = 0
        store.transaction {
            // Folders first, so a feed's folder list can point at folders from the same batch.
            for (record in records.filter { it.kind == FeedSyncIds.KIND_FOLDER }) {
                if (applyFolder(record, device)) applied++
            }
            val feeds = records.filter { it.kind == FeedSyncIds.KIND_FEED }
            if (feeds.isNotEmpty()) {
                for (record in feeds) {
                    if (applyFeed(record, device)) applied++
                }
            }
        }
        return ApplyResult(applied, emptyList())
    }

    private suspend fun applyFolder(record: SyncRecord, device: String): Boolean {
        val local = dao.folderByUuid(record.id)
        if (local != null && SyncMerge.compare(local.record(device), record) >= 0) return false
        val tombstone = dao.tombstone(record.kind, record.id)
        if (tombstone != null && SyncMerge.compare(tombstone.record(device), record) >= 0) return false
        if (record.deleted) {
            dao.upsertTombstone(FeedTombstoneEntity(record.kind, record.id, record.updatedAt))
            if (local == null) return false
            dao.deleteFolder(local.id)
            return true
        }
        val data = record.decode(FeedFolderData.serializer()) ?: return false
        if (local == null) {
            dao.insertFolder(FeedFolderEntity(uuid = record.id, name = data.name, sortOrder = data.order, updatedAt = record.updatedAt))
        } else {
            dao.updateFolder(local.copy(name = data.name, sortOrder = data.order, updatedAt = record.updatedAt))
        }
        dao.deleteTombstone(record.kind, record.id)
        return true
    }

    private suspend fun applyFeed(record: SyncRecord, device: String): Boolean {
        val local = dao.feeds().filter { FeedSyncIds.feedId(it.url) == record.id }.maxByOrNull { it.updatedAt }
        if (local != null) {
            val folders = dao.folderIdsOf(local.id).mapNotNull { dao.folder(it)?.uuid }
            if (SyncMerge.compare(local.record(folders, device), record) >= 0) return false
        }
        val tombstone = dao.tombstone(record.kind, record.id)
        if (tombstone != null && SyncMerge.compare(tombstone.record(device), record) >= 0) return false
        if (record.deleted) {
            dao.upsertTombstone(FeedTombstoneEntity(record.kind, record.id, record.updatedAt))
            if (local == null) return false
            dao.deleteFeed(local.id)
            return true
        }
        val data = record.decode(FeedData.serializer()) ?: return false
        val feedId = if (local == null) {
            dao.feedByUrl(data.url)?.let { return false } // same address, different id: impossible unless normalization changed
            dao.insertFeed(
                FeedEntity(url = data.url, title = data.title, fullText = data.fullText, createdAt = record.updatedAt, updatedAt = record.updatedAt),
            )
        } else {
            dao.updateFeed(local.copy(title = data.title, fullText = data.fullText, updatedAt = record.updatedAt))
            local.id
        }
        if (data.fullText && local?.fullText != true) dao.queueUnreadForFullText(feedId)
        dao.clearLinks(feedId)
        dao.insertLinks(data.folders.mapNotNull { dao.folderByUuid(it)?.id }.map { FeedFolderLinkEntity(feedId, it) })
        dao.deleteTombstone(record.kind, record.id)
        return true
    }

    override suspend fun syncFiles(folder: SyncFolder, device: String) = SyncExtension.FileReport()

    private fun FeedEntity.record(folderUuids: List<String>, device: String) = SyncRecord(
        kind = FeedSyncIds.KIND_FEED,
        id = FeedSyncIds.feedId(url),
        updatedAt = updatedAt,
        device = device,
        data = FeedData(url, title, fullText, folderUuids.sorted()).toJson(FeedData.serializer()),
    )

    private fun FeedFolderEntity.record(device: String) = SyncRecord(
        kind = FeedSyncIds.KIND_FOLDER,
        id = uuid,
        updatedAt = updatedAt,
        device = device,
        data = FeedFolderData(name, sortOrder).toJson(FeedFolderData.serializer()),
    )

    private fun FeedTombstoneEntity.record(device: String) = SyncRecord(kind, syncId, deletedAt, device, deleted = true)

    private fun <T> T.toJson(serializer: KSerializer<T>): JsonObject = SyncJson.encodeToJsonElement(serializer, this).jsonObject

    private fun <T> SyncRecord.decode(serializer: KSerializer<T>): T? =
        data?.let { runCatching { SyncJson.decodeFromJsonElement(serializer, it) }.getOrNull() }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class FeedsSyncModule {
    @Binds
    @IntoSet
    abstract fun feedsSync(impl: FeedsSync): SyncExtension
}

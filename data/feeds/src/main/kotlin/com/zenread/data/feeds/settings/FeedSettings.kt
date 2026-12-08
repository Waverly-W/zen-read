package com.zenread.data.feeds.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.zenread.data.feeds.rsshub.RssHub
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** 设置 → 订阅 (docs/feeds.md §5.1, §5.4, §4.2). */
data class FeedSettings(
    /** One of [REFRESH_INTERVALS]. */
    val refreshIntervalHours: Int = DEFAULT_REFRESH_HOURS,
    val wifiOnly: Boolean = false,
    /** Read items older than this (since they were read) are deleted. */
    val seenRetentionDays: Int = 30,
    /** Unread items published longer ago than this are deleted. */
    val unseenRetentionDays: Int = 90,
    /** Newest items kept per feed. */
    val maxItemsPerFeed: Int = 500,
    /** RSSHub instance, e.g. `https://rsshub.example.com` (no trailing slash); empty = not set. */
    val rssHubInstance: String = "",
) {
    companion object {
        val REFRESH_INTERVALS = listOf(1, 3, 6, 12)
        const val DEFAULT_REFRESH_HOURS = 3
    }
}

private val Context.feedSettingsStore: DataStore<Preferences> by preferencesDataStore(name = "feed_settings")

@Singleton
class FeedSettingsRepository internal constructor(private val store: DataStore<Preferences>) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.feedSettingsStore)

    val settings: Flow<FeedSettings> = store.data.map { it.toSettings() }.distinctUntilChanged()

    suspend fun current(): FeedSettings = settings.first()

    /** Ignores values other than 1, 3, 6 and 12. */
    suspend fun setRefreshIntervalHours(hours: Int) {
        if (hours !in FeedSettings.REFRESH_INTERVALS) return
        store.edit { it[REFRESH_HOURS] = hours }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        store.edit { it[WIFI_ONLY] = enabled }
    }

    suspend fun setSeenRetentionDays(days: Int) {
        store.edit { it[SEEN_DAYS] = days.coerceIn(1, MAX_DAYS) }
    }

    suspend fun setUnseenRetentionDays(days: Int) {
        store.edit { it[UNSEEN_DAYS] = days.coerceIn(1, MAX_DAYS) }
    }

    suspend fun setMaxItemsPerFeed(count: Int) {
        store.edit { it[MAX_ITEMS] = count.coerceIn(10, 10_000) }
    }

    /**
     * Stores the instance address as [RssHub.normalizeInstance] gives it. Use
     * [com.zenread.data.feeds.rsshub.RssHubInstanceChanger] to also move existing subscriptions.
     */
    internal suspend fun setRssHubInstance(url: String) {
        store.edit { it[RSSHUB] = RssHub.normalizeInstance(url).orEmpty() }
    }

    /**
     * When the 「订阅」 list was last on screen (0 = never). Items fetched after it are new, and the
     * tab shows a dot for them (docs/feeds.md §9). Kept apart from [settings]: not a preference.
     */
    val listSeenAt: Flow<Long> = store.data.map { it[LIST_SEEN_AT] ?: 0L }.distinctUntilChanged()

    suspend fun setListSeenAt(time: Long) {
        store.edit { it[LIST_SEEN_AT] = time }
    }

    private fun Preferences.toSettings() = FeedSettings(
        refreshIntervalHours = this[REFRESH_HOURS]?.takeIf { it in FeedSettings.REFRESH_INTERVALS } ?: FeedSettings.DEFAULT_REFRESH_HOURS,
        wifiOnly = this[WIFI_ONLY] ?: false,
        seenRetentionDays = this[SEEN_DAYS] ?: 30,
        unseenRetentionDays = this[UNSEEN_DAYS] ?: 90,
        maxItemsPerFeed = this[MAX_ITEMS] ?: 500,
        rssHubInstance = this[RSSHUB].orEmpty(),
    )

    private companion object {
        const val MAX_DAYS = 3650
        val REFRESH_HOURS = intPreferencesKey("refresh_interval_hours")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val SEEN_DAYS = intPreferencesKey("seen_retention_days")
        val UNSEEN_DAYS = intPreferencesKey("unseen_retention_days")
        val MAX_ITEMS = intPreferencesKey("max_items_per_feed")
        val RSSHUB = stringPreferencesKey("rsshub_instance")
        val LIST_SEEN_AT = longPreferencesKey("list_seen_at")
    }
}

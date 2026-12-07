package com.zenread.data.feeds.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.zenread.core.common.ApplicationScope
import com.zenread.data.feeds.db.FeedsDatabase
import com.zenread.data.feeds.settings.FeedSettings
import com.zenread.data.feeds.settings.FeedSettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the WorkManager jobs in line with the settings (docs/feeds.md §5.1, §5.4): while there is
 * at least one subscription, [FeedRefreshWorker] every 1/3/6/12 hours (network required, unmetered
 * when 「仅 Wi-Fi」) and [FeedCleanupWorker] once a day; with no subscriptions both are cancelled.
 * Started once by [FeedsInitializer].
 */
@Singleton
class FeedRefreshScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: FeedSettingsRepository,
    private val database: FeedsDatabase,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val started = AtomicBoolean(false)
    private val workManager get() = WorkManager.getInstance(context)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            val hasFeeds = database.feeds().observeFeedCount().map { it > 0 }.distinctUntilChanged()
            combine(hasFeeds, settings.settings.map { it.refreshIntervalHours to it.wifiOnly }.distinctUntilChanged()) { any, plan -> any to plan }
                .collect { (any, plan) ->
                    if (any) schedule(plan.first, plan.second) else cancel()
                }
        }
    }

    private fun schedule(intervalHours: Int, wifiOnly: Boolean) {
        val hours = intervalHours.takeIf { it in FeedSettings.REFRESH_INTERVALS } ?: FeedSettings.DEFAULT_REFRESH_HOURS
        val refresh = PeriodicWorkRequestBuilder<FeedRefreshWorker>(hours.toLong(), TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        workManager.enqueueUniquePeriodicWork(WORK_REFRESH, ExistingPeriodicWorkPolicy.UPDATE, refresh)
        val cleanup = PeriodicWorkRequestBuilder<FeedCleanupWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
        workManager.enqueueUniquePeriodicWork(WORK_CLEANUP, ExistingPeriodicWorkPolicy.KEEP, cleanup)
    }

    private fun cancel() {
        workManager.cancelUniqueWork(WORK_REFRESH)
        workManager.cancelUniqueWork(WORK_CLEANUP)
    }

    private companion object {
        const val WORK_REFRESH = "zenread-feeds-refresh"
        const val WORK_CLEANUP = "zenread-feeds-cleanup"
    }
}

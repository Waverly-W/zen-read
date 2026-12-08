package com.zenread.data.feeds.work

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.startup.Initializer
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlin.coroutines.cancellation.CancellationException

/** Dependencies for the workers; like `SyncWorker`, no custom WorkerFactory is needed. */
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface FeedsWorkEntryPoint {
    fun feedRefresher(): FeedRefresher
    fun feedCleaner(): FeedCleaner
    fun feedRefreshScheduler(): FeedRefreshScheduler
}

private fun Context.feedsEntryPoint() = EntryPointAccessors.fromApplication(applicationContext, FeedsWorkEntryPoint::class.java)

/**
 * Periodic refresh of every due feed (docs/feeds.md §5.1), then full-text extraction on an
 * unmetered network. Failures are recorded per feed.
 */
class FeedRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val refresher = applicationContext.feedsEntryPoint().feedRefresher()
        refresher.refreshAll(manual = false)
        refresher.extractPendingOnUnmetered()
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("ZenFeeds", "Feed refresh failed", e)
        Result.retry()
    }
}

/** Daily cleanup (docs/feeds.md §5.4). */
class FeedCleanupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        applicationContext.feedsEntryPoint().feedCleaner().clean()
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("ZenFeeds", "Feed cleanup failed", e)
        Result.failure()
    }
}

/**
 * Starts [FeedRefreshScheduler] when the first activity is created, without touching the app's
 * `Application` class (same approach as `SyncInitializer`).
 */
class FeedsInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        val application = context.applicationContext as? Application ?: return
        application.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    application.unregisterActivityLifecycleCallbacks(this)
                    try {
                        application.feedsEntryPoint().feedRefreshScheduler().start()
                    } catch (e: IllegalStateException) {
                        // Not a Hilt application (e.g. a test harness): no scheduled refresh.
                        Log.w("ZenFeeds", "Feed refresh scheduler not started", e)
                    }
                }

                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}

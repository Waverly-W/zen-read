package com.zenread.feature.widget

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.time.Duration
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Background refreshes: once just after each local midnight (today's minutes, streak and quote
 * depend on the date) and every [PERIOD_HOURS] hours as a fallback for changes made while the
 * change watcher was not running. No constraints; a refresh is a few local queries.
 */
internal object WidgetWork {
    private const val PERIODIC = "widget-refresh"
    private const val MIDNIGHT = "widget-midnight"
    const val KEY_MIDNIGHT = "midnight"
    private const val PERIOD_HOURS = 3L

    fun schedule(context: Context) {
        val work = WorkManager.getInstance(context)
        work.enqueueUniquePeriodicWork(
            PERIODIC,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<WidgetRefreshWorker>(PERIOD_HOURS, TimeUnit.HOURS).build(),
        )
        scheduleMidnight(context, ExistingWorkPolicy.KEEP)
    }

    /**
     * The next midnight run. From inside that run, [ExistingWorkPolicy.APPEND_OR_REPLACE] chains the
     * next one after it instead of cancelling the running worker (which REPLACE would do).
     */
    fun scheduleMidnight(context: Context, policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<WidgetRefreshWorker>()
            .setInitialDelay(millisUntilNextMidnight(ZonedDateTime.now()), TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(KEY_MIDNIGHT to true))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(MIDNIGHT, policy, request)
    }

    fun cancel(context: Context) {
        val work = WorkManager.getInstance(context)
        work.cancelUniqueWork(PERIODIC)
        work.cancelUniqueWork(MIDNIGHT)
    }

    /** Time from [now] to a few seconds past the next local midnight (DST-aware). */
    fun millisUntilNextMidnight(now: ZonedDateTime): Long {
        val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
        return Duration.between(now, midnight).toMillis() + MIDNIGHT_SLACK_MS
    }

    /** So the run lands on the new day even if the clock is slightly behind the scheduler's. */
    private const val MIDNIGHT_SLACK_MS = 30_000L
}

/** Runs [WidgetWork]'s refreshes. Dependencies come from Hilt through [WidgetEntryPoint]. */
class WidgetRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val updater = WidgetEntryPoint.get(applicationContext).widgetUpdater()
        if (updater.installed().isEmpty()) {
            WidgetWork.cancel(applicationContext)
            return Result.success()
        }
        updater.refresh()
        // A process started by this run starts the change watcher too (WidgetInitializer).
        if (inputData.getBoolean(WidgetWork.KEY_MIDNIGHT, false)) {
            WidgetWork.scheduleMidnight(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        }
        return Result.success()
    }
}

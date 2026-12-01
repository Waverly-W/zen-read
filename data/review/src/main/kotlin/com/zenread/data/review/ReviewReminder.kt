package com.zenread.data.review

import android.Manifest
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.startup.Initializer
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkManagerInitializer
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The intent contract between the reminder notification and `MainActivity`: an explicit intent
 * for the launcher activity with its own action (like the widgets' `WidgetLinks`), so a running
 * app receives it in `onNewIntent` instead of the extras being dropped.
 */
object ReviewLinks {
    const val ACTION_OPEN = "com.zenread.action.OPEN_DAILY_REVIEW"

    fun isOpenReview(intent: Intent?): Boolean = intent?.action == ACTION_OPEN

    fun intent(context: Context): Intent {
        val launcher = context.packageManager.getLaunchIntentForPackage(context.packageName)?.component
            ?: ComponentName(context.packageName, "${context.packageName}.MainActivity")
        return Intent(ACTION_OPEN).apply {
            component = launcher
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
    }
}

/**
 * The daily reminder: one unique one-time work request at the next reminder time, which
 * schedules the next one from inside its run ([ExistingWorkPolicy.APPEND_OR_REPLACE], so the
 * running worker is not cancelled). Off by default.
 */
object ReviewReminder {
    private const val WORK = "daily-review-reminder"
    const val CHANNEL_ID = "daily_review"
    private const val NOTIFICATION_ID = 0x5245 // "RE"

    /** Schedules (or with the reminder off, cancels) the next reminder for [settings]. */
    fun apply(context: Context, settings: ReviewSettings, policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE) {
        val work = WorkManager.getInstance(context)
        if (!settings.reminderEnabled) {
            work.cancelUniqueWork(WORK)
            return
        }
        val delay = ReminderTime.millisUntilNext(ZonedDateTime.now(), settings.reminderMinuteOfDay)
        val request = OneTimeWorkRequestBuilder<ReviewReminderWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .build()
        work.enqueueUniqueWork(WORK, policy, request)
    }

    /** Whether the app may post notifications (Android 13+ runtime permission, or not blocked). */
    fun canNotify(context: Context): Boolean {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return granted && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    internal fun show(context: Context, remaining: Int) {
        if (!canNotify(context)) return
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(context.getString(R.string.review_channel_name))
                .setDescription(context.getString(R.string.review_channel_description))
                .build(),
        )
        val tap = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            ReviewLinks.intent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_review_notification)
            .setContentTitle(context.getString(R.string.review_notification_title))
            .setContentText(context.resources.getQuantityString(R.plurals.review_notification_text, remaining, remaining))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
        try {
            manager.notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            // Permission revoked between the check and the post.
            Log.w(TAG, "Reminder not shown", e)
        }
    }

    internal const val TAG = "DailyReview"
}

/** Shows the reminder when there is something left to review today, then schedules the next. */
class ReviewReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val entry = ReviewEntryPoint.get(applicationContext)
        val settings = entry.reviewSettings().current()
        if (!settings.reminderEnabled) return Result.success()
        try {
            val session = entry.reviewRepository().session()
            val due = !session.dailyDoneToday && session.remaining > 0
            if (due && entry.reviewSettings().claimReminderDay(session.day)) {
                ReviewReminder.show(applicationContext, session.remaining)
            }
        } finally {
            ReviewReminder.apply(applicationContext, settings, ExistingWorkPolicy.APPEND_OR_REPLACE)
        }
        return Result.success()
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReviewEntryPoint {
    fun reviewRepository(): ReviewRepository

    fun reviewSettings(): ReviewSettingsRepository

    companion object {
        fun get(context: Context): ReviewEntryPoint =
            EntryPointAccessors.fromApplication(context.applicationContext, ReviewEntryPoint::class.java)
    }
}

/**
 * Makes sure an enabled reminder is scheduled at every process start ([ExistingWorkPolicy.KEEP]
 * leaves a pending one alone). WorkManager keeps work across reboots and updates; this repairs
 * the chain if a run ever failed before scheduling the next. Reads DataStore directly, so it
 * does not need Hilt, which is created later in `Application.onCreate`.
 */
class ReviewReminderInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        val app = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                val settings = ReviewPreferences.read(app.reviewDataStore.data.first())
                if (settings.reminderEnabled) ReviewReminder.apply(app, settings, ExistingWorkPolicy.KEEP)
            }.onFailure { Log.w(ReviewReminder.TAG, "Reminder not checked", it) }
        }
    }

    // WorkManager must be initialized first.
    override fun dependencies(): List<Class<out Initializer<*>>> = listOf(WorkManagerInitializer::class.java)
}

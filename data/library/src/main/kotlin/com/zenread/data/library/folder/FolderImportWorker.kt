package com.zenread.data.library.folder

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.zenread.core.common.AppLaunch
import com.zenread.data.library.R
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface FolderImportEntryPoint {
    fun folderImports(): FolderImports
}

/**
 * Runs one folder import ([FolderImports.run]) as a foreground service, so it keeps going when
 * the app is left and is not stopped after ten minutes (docs/folder-import.md §3.1). Its
 * notification is the one Android requires for that; the app removes POST_NOTIFICATIONS, so from
 * Android 13 on it shows only in the system's list of running apps. If the system stops the work
 * anyway, WorkManager runs it again and it resumes from the manifest.
 */
internal class FolderImportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private var foreground = true

    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_ID) ?: return Result.failure()
        val imports = EntryPointAccessors.fromApplication(applicationContext, FolderImportEntryPoint::class.java).folderImports()
        return try {
            imports.run(id) { manifest, current ->
                setProgress(workDataOf(KEY_DONE to manifest.done, KEY_TOTAL to manifest.total, KEY_CURRENT to current))
                showProgress(manifest.rootName, manifest.done, manifest.total, current)
            }
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(FolderImports.TAG, "Folder import failed", e)
            Result.failure()
        }
    }

    private suspend fun showProgress(folder: String, done: Int, total: Int, current: String?) {
        if (!foreground) return
        try {
            setForeground(foregroundInfo(folder, done, total, current))
        } catch (e: IllegalStateException) {
            // Started again while the app is in the background (Android 12+ refuses a foreground
            // service then): carry on as ordinary work.
            Log.w(FolderImports.TAG, "Folder import runs without a foreground service", e)
            foreground = false
        }
    }

    private fun foregroundInfo(folder: String, done: Int, total: Int, current: String?): ForegroundInfo {
        val context = applicationContext
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.folder_import_channel), NotificationManager.IMPORTANCE_LOW),
            )
        }
        val open = PendingIntent.getActivity(
            context,
            0,
            AppLaunch.intent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_folder_import)
            .setContentTitle(context.getString(R.string.folder_import_notification_title, folder, done, total))
            .setContentText(current)
            .setProgress(total, done, total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.folder_import_cancel), WorkManager.getInstance(context).createCancelPendingIntent(id))
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val KEY_ID = "id"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_CURRENT = "current"
        private const val CHANNEL = "folder_import"
        private const val NOTIFICATION_ID = 7301
    }
}

package com.zenread.data.sync.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.zenread.data.sync.SyncEntryPoint
import com.zenread.data.sync.SyncOutcome
import com.zenread.data.sync.SyncTrigger
import dagger.hilt.android.EntryPointAccessors

/**
 * Runs an automatic sync. Dependencies come from a Hilt entry point rather than
 * `@HiltWorker`, so the app needs no custom WorkManager configuration.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val entry = EntryPointAccessors.fromApplication(applicationContext, SyncEntryPoint::class.java)
        val trigger = if (inputData.getBoolean(KEY_PENDING, false)) SyncTrigger.PENDING else SyncTrigger.AUTO
        return when (val outcome = entry.syncManager().sync(trigger)) {
            is SyncOutcome.Success, SyncOutcome.Disabled, SyncOutcome.UpToDate -> Result.success()
            is SyncOutcome.Deferred -> {
                entry.syncScheduler().scheduleAfterChange(outcome.delayMillis)
                Result.success()
            }
            // The failure is already recorded for the settings page; let WorkManager back off
            // on transient errors, but do not hammer a server that rejects us.
            is SyncOutcome.Failure ->
                if (outcome.error.retryable && runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
        }
    }

    internal companion object {
        private const val MAX_RETRIES = 3
        private const val KEY_PENDING = "pending"

        /** Input of one-off work, which another sync may make unnecessary ([SyncTrigger.PENDING]). */
        val PENDING: Data = workDataOf(KEY_PENDING to true)
    }
}

package com.zenread.feature.settings.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/** What a check found. */
sealed interface UpdateCheckResult {
    data class Available(val release: AppRelease) : UpdateCheckResult

    data class UpToDate(val version: String) : UpdateCheckResult

    data object Failed : UpdateCheckResult
}

/**
 * Asks GitHub for the newest published release of Zen Read and compares it with the installed
 * version. Drafts and pre-releases are never "latest", so only real releases are offered.
 */
@Singleton
class UpdateChecker @Inject constructor(
    @ApplicationContext private val context: Context,
    client: OkHttpClient,
    private val json: Json,
) {
    // A check runs in the background at startup; give up quickly on a bad connection.
    private val client = client.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    val currentVersion: String by lazy {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, 0)
        }
        info.versionName.orEmpty()
    }

    suspend fun check(): UpdateCheckResult = try {
        val release = latest()
        if (Releases.isNewer(release.version, currentVersion)) {
            UpdateCheckResult.Available(release)
        } else {
            UpdateCheckResult.UpToDate(currentVersion)
        }
    } catch (e: IOException) {
        Log.w(TAG, "Update check failed: ${e.javaClass.simpleName}")
        UpdateCheckResult.Failed
    } catch (e: SerializationException) {
        Log.w(TAG, "Update check got an unexpected response: ${e.javaClass.simpleName}")
        UpdateCheckResult.Failed
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "Update check got an unexpected response: ${e.javaClass.simpleName}")
        UpdateCheckResult.Failed
    }

    private suspend fun latest(): AppRelease = runInterruptible(Dispatchers.IO) {
        val request = Request.Builder()
            .url(LATEST_RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            Releases.parse(json, response.body.string())
        }
    }

    private companion object {
        const val TAG = "ZenUpdate"
        const val LATEST_RELEASE_API = "https://api.github.com/repos/Waverly-W/zen-read/releases/latest"
    }
}

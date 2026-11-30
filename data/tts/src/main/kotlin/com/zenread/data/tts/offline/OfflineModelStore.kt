package com.zenread.data.tts.offline

import android.content.Context
import android.util.Log
import com.zenread.data.tts.await
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Where a voice pack stands on this device. */
sealed interface PackState {
    data object NotInstalled : PackState

    /** Downloading and unpacking at the same time; [downloaded] counts archive bytes. */
    data class Downloading(val downloaded: Long, val total: Long) : PackState {
        val fraction: Float get() = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
    }

    data object Installed : PackState

    data class Failed(val reason: Reason) : PackState

    enum class Reason { NETWORK, CHECKSUM, NO_SPACE, STORAGE }
}

/**
 * Downloads, verifies and deletes offline voice packs under `files/tts-models/<pack id>/`.
 * A pack is unpacked into `<id>.partial/` while it downloads and only renamed into place once its
 * checksum matches, so a pack directory that exists is always complete.
 */
@Singleton
class OfflineModelStore @Inject constructor(
    @ApplicationContext context: Context,
    private val client: OkHttpClient,
) {
    private val root = File(context.filesDir, "tts-models")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<String, Job>()

    private val _states = MutableStateFlow(OfflineVoicePacks.all.associate { it.id to initialState(it) })
    val states: StateFlow<Map<String, PackState>> = _states.asStateFlow()

    /** Listeners (the synthesizer) that must let go of a pack before its files disappear. */
    internal var beforeDelete: suspend (OfflineVoicePack) -> Unit = {}

    init {
        // Leftovers of downloads the process did not live to finish.
        scope.launch { root.listFiles { f -> f.name.endsWith(PARTIAL) }?.forEach { it.deleteRecursively() } }
    }

    fun directory(pack: OfflineVoicePack): File? = File(root, pack.id).takeIf { it.isDirectory }

    fun installedPacks(): List<OfflineVoicePack> = OfflineVoicePacks.all.filter { directory(it) != null }

    fun download(pack: OfflineVoicePack) {
        synchronized(jobs) {
            if (jobs[pack.id]?.isActive == true) return
            setState(pack, PackState.Downloading(0, pack.downloadBytes))
            jobs[pack.id] = scope.launch {
                val result = try {
                    install(pack)
                    PackState.Installed
                } catch (e: CancellationException) {
                    setState(pack, initialState(pack))
                    throw e
                } catch (e: PackFailure) {
                    Log.w(TAG, "Pack ${pack.id} failed: ${e.reason}")
                    PackState.Failed(e.reason)
                } catch (e: IOException) {
                    Log.w(TAG, "Pack ${pack.id} failed: ${e.javaClass.simpleName}")
                    PackState.Failed(PackState.Reason.NETWORK)
                }
                setState(pack, result)
            }
        }
    }

    fun cancel(pack: OfflineVoicePack) {
        synchronized(jobs) { jobs.remove(pack.id) }?.cancel()
    }

    suspend fun delete(pack: OfflineVoicePack) {
        cancel(pack)
        beforeDelete(pack)
        withContext(Dispatchers.IO) { File(root, pack.id).deleteRecursively() }
        setState(pack, PackState.NotInstalled)
    }

    private suspend fun install(pack: OfflineVoicePack) {
        root.mkdirs()
        if (root.usableSpace < pack.installBytes + pack.downloadBytes / 4) throw PackFailure(PackState.Reason.NO_SPACE)
        val partial = File(root, pack.id + PARTIAL)
        partial.deleteRecursively()
        if (!partial.mkdirs()) throw PackFailure(PackState.Reason.STORAGE)
        try {
            val response = client.newCall(Request.Builder().url(pack.url).build()).await()
            val digest = response.use {
                if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                val body = it.body
                var reported = 0L
                runInterruptible {
                    PackArchive.extract(body.byteStream(), pack.archiveRoot, partial, pack.skippedPaths) { read ->
                        // Every 256 KB is plenty for a progress bar.
                        if (read - reported >= PROGRESS_STEP) {
                            reported = read
                            setState(pack, PackState.Downloading(read, pack.downloadBytes))
                        }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            if (digest != pack.sha256) throw PackFailure(PackState.Reason.CHECKSUM)
            val target = File(root, pack.id)
            target.deleteRecursively()
            if (!partial.renameTo(target)) throw PackFailure(PackState.Reason.STORAGE)
        } finally {
            partial.deleteRecursively()
        }
    }

    private fun initialState(pack: OfflineVoicePack): PackState =
        if (File(root, pack.id).isDirectory) PackState.Installed else PackState.NotInstalled

    private fun setState(pack: OfflineVoicePack, state: PackState) {
        _states.update { it + (pack.id to state) }
    }

    private class PackFailure(val reason: PackState.Reason) : Exception(reason.name)

    private companion object {
        const val TAG = "ZenOfflineTts"
        const val PARTIAL = ".partial"
        const val PROGRESS_STEP = 256L * 1024
    }
}

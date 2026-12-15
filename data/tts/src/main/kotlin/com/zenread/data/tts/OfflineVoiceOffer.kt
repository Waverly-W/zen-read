package com.zenread.data.tts

import com.zenread.data.tts.offline.OfflineModelStore
import com.zenread.data.tts.offline.OfflineVoicePacks
import com.zenread.data.tts.offline.PackState
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Whether the read-aloud bar should suggest downloading the offline voice. */
enum class OfflineOfferStatus {
    /** Nothing happened that calls for it. */
    NONE,

    /** Auto mode had to read with the system engine; suggest the download once online. */
    DUE,

    /** Accepted or declined: never asked again. */
    DONE,
}

/** The card the read-aloud bar shows about the offline voice. */
sealed interface OfflineOffer {
    data object Asking : OfflineOffer

    data class Downloading(val fraction: Float) : OfflineOffer

    /** Installed: auto mode uses it from now on when there is no network. */
    data object Ready : OfflineOffer

    data object Failed : OfflineOffer
}

/**
 * Out of the box, auto mode reads with Edge and falls back to the phone's own engine without a
 * network, which on many phones sounds poor or has no Chinese voice at all. The first time that
 * happens, the next session that has a network suggests downloading the small offline voice
 * (Xiaoya, 14 MB), once. Not bundled: it would grow the app for readers who are always online,
 * and its training data is licensed for non-commercial use.
 */
@Singleton
class OfflineVoiceOffer @Inject constructor(
    private val repository: TtsSettingsRepository,
    private val store: OfflineModelStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _offer = MutableStateFlow<OfflineOffer?>(null)
    val offer: StateFlow<OfflineOffer?> = _offer.asStateFlow()
    private var watcher: Job? = null

    /** Auto mode is reading with the system engine: suggest the download next time. */
    suspend fun noteSystemFallback() {
        if (repository.offlineOfferStatus() == OfflineOfferStatus.NONE && !anyInstalled()) {
            repository.setOfflineOfferStatus(OfflineOfferStatus.DUE)
        }
    }

    /** Auto mode is reading online: the moment to download, if a fallback asked for it. */
    suspend fun offerIfDue() {
        if (_offer.value != null) return
        if (shouldOffer(repository.offlineOfferStatus(), anyInstalled())) _offer.value = OfflineOffer.Asking
    }

    fun accept() {
        scope.launch { repository.setOfflineOfferStatus(OfflineOfferStatus.DONE) }
        store.download(PACK)
        watch()
    }

    fun decline() {
        _offer.value = null
        scope.launch { repository.setOfflineOfferStatus(OfflineOfferStatus.DONE) }
    }

    /** Hides the card; a download keeps going (the settings page shows it). */
    fun dismiss() {
        watcher?.cancel()
        _offer.value = null
    }

    private fun watch() {
        watcher?.cancel()
        watcher = scope.launch {
            val states = store.states.map { it[PACK.id] }.distinctUntilChanged()
            val end = states.first { state ->
                if (state is PackState.Downloading) _offer.value = OfflineOffer.Downloading(state.fraction)
                state !is PackState.Downloading
            }
            when (end) {
                PackState.Installed -> {
                    _offer.value = OfflineOffer.Ready
                    delay(READY_MILLIS)
                    if (_offer.value == OfflineOffer.Ready) _offer.value = null
                }
                is PackState.Failed -> {
                    _offer.value = OfflineOffer.Failed
                    // Ask again next time rather than leave the reader without it.
                    repository.setOfflineOfferStatus(OfflineOfferStatus.DUE)
                }
                // Cancelled from the settings page.
                else -> _offer.value = null
            }
        }
    }

    private suspend fun anyInstalled(): Boolean = withContext(Dispatchers.IO) { store.installedPacks().isNotEmpty() }

    companion object {
        /** The voice suggested: small and quick enough for any phone. */
        val PACK = OfflineVoicePacks.PIPER_XIAOYA
        private const val READY_MILLIS = 6_000L

        fun shouldOffer(status: OfflineOfferStatus, offlineVoiceInstalled: Boolean): Boolean =
            status == OfflineOfferStatus.DUE && !offlineVoiceInstalled
    }
}

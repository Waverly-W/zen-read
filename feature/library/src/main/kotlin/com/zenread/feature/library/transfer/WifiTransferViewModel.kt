package com.zenread.feature.library.transfer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.library.transfer.LanAddressMonitor
import com.zenread.data.library.transfer.LanState
import com.zenread.data.library.transfer.TransferItem
import com.zenread.data.library.transfer.TransferRules
import com.zenread.data.library.transfer.TransferServer
import com.zenread.data.library.transfer.WifiTransferServers
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class TransferPhase { CHECKING, NO_NETWORK, STARTING, RUNNING, PAUSED, ERROR }

/** A received file; [key] stays unique across server restarts. */
data class ReceivedEntry(val key: String, val item: TransferItem)

data class WifiTransferUiState(
    val phase: TransferPhase = TransferPhase.CHECKING,
    /** The address to open on the computer, while [TransferPhase.RUNNING]. */
    val url: String? = null,
    val ethernet: Boolean = false,
    /** Newest first. */
    val received: List<ReceivedEntry> = emptyList(),
)

/**
 * Runs the Wi-Fi transfer server while the screen is open (ARCHITECTURE.md §21): on the
 * current Wi-Fi/Ethernet address, restarted on a new address when the network changes, and
 * stopped when there is none, when the screen closes, or after [BACKGROUND_GRACE_MS] in the
 * background. The token stays the same for the whole visit, so an open page on the computer
 * keeps working after a restart on the same address.
 */
@HiltViewModel
class WifiTransferViewModel @Inject constructor(
    lan: LanAddressMonitor,
    private val servers: WifiTransferServers,
) : ViewModel() {

    private val token = TransferRules.newToken()
    private val foreground = MutableStateFlow(true)
    private val attempt = MutableStateFlow(0)
    private val _state = MutableStateFlow(WifiTransferUiState())
    val state: StateFlow<WifiTransferUiState> = _state.asStateFlow()

    @Volatile private var server: TransferServer? = null
    private var generation = 0
    private var pauseJob: Job? = null

    init {
        viewModelScope.launch {
            combine(lan.state, foreground, attempt) { network, visible, _ -> network to visible }
                .collectLatest { (network, visible) -> serve(network, visible) }
        }
    }

    fun retry() {
        attempt.update { it + 1 }
    }

    fun onForeground() {
        pauseJob?.cancel()
        pauseJob = null
        foreground.value = true
    }

    /** Stops the server after a grace period, but never in the middle of an upload. */
    fun onBackground() {
        pauseJob?.cancel()
        pauseJob = viewModelScope.launch {
            delay(BACKGROUND_GRACE_MS)
            while ((server?.activeUploads ?: 0) > 0) delay(1_000)
            foreground.value = false
        }
    }

    private suspend fun serve(network: LanState, visible: Boolean) {
        val address = (network as? LanState.Available)?.address
        when {
            address == null -> _state.update { it.copy(phase = TransferPhase.NO_NETWORK, url = null) }
            !visible -> _state.update { it.copy(phase = TransferPhase.PAUSED, url = null) }
            else -> {
                _state.update { it.copy(phase = TransferPhase.STARTING, url = null) }
                val gen = ++generation
                val created = try {
                    servers.create(address, token) { item -> onItem(gen, item) }
                } catch (_: IOException) {
                    _state.update { it.copy(phase = TransferPhase.ERROR) }
                    return
                }
                try {
                    withContext(Dispatchers.IO) { created.start() }
                    server = created
                    _state.update {
                        it.copy(
                            phase = TransferPhase.RUNNING,
                            url = created.url.removeSuffix("/"),
                            ethernet = (network as LanState.Available).ethernet,
                        )
                    }
                    awaitCancellation()
                } catch (_: IOException) {
                    _state.update { it.copy(phase = TransferPhase.ERROR) }
                } finally {
                    server = null
                    created.stop()
                }
            }
        }
    }

    /** Called from server threads. */
    private fun onItem(gen: Int, item: TransferItem) {
        val key = "$gen-${item.id}"
        _state.update { state ->
            val index = state.received.indexOfFirst { it.key == key }
            val entry = ReceivedEntry(key, item)
            val list = if (index < 0) {
                listOf(entry) + state.received
            } else {
                state.received.toMutableList().also { it[index] = entry }
            }
            state.copy(received = list)
        }
    }

    private companion object {
        const val BACKGROUND_GRACE_MS = 60_000L
    }
}

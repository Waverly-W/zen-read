package com.zenread.feature.feeds.share

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.feeds.save.BackgroundArticleSaver
import com.zenread.data.feeds.save.SaveFailure
import com.zenread.data.feeds.save.SaveResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal sealed interface ShareUiState {
    data object Idle : ShareUiState

    data class Saving(val url: String) : ShareUiState

    data class Saved(val url: String, val bookId: Long, val alreadyExisted: Boolean) : ShareUiState

    /** [url] is null when the shared text had no web address. */
    data class Failed(val url: String?, val reason: SaveFailure?, val httpCode: Int? = null) : ShareUiState
}

@HiltViewModel
internal class ShareArticleViewModel @Inject constructor(
    private val saver: BackgroundArticleSaver,
) : ViewModel() {
    private val _state = MutableStateFlow<ShareUiState>(ShareUiState.Idle)
    val state: StateFlow<ShareUiState> = _state.asStateFlow()

    private var watcher: Job? = null

    /**
     * Starts saving the first web address in [text]. Repeated calls (recreation) are ignored
     * unless [replace] is set for a newly delivered share; an earlier save keeps running.
     */
    fun start(text: String?, replace: Boolean = false) {
        if (!replace && _state.value != ShareUiState.Idle) return
        watcher?.cancel()
        val url = SharedText.firstUrl(text)
        if (url == null) {
            _state.value = ShareUiState.Failed(null, null)
            return
        }
        _state.value = ShareUiState.Saving(url)
        // The save runs in the application scope; leaving this screen does not cancel it.
        val job = saver.save(url)
        watcher = viewModelScope.launch {
            _state.value = when (val result = job.await()) {
                is SaveResult.Saved -> ShareUiState.Saved(url, result.bookId, result.alreadyExisted)
                is SaveResult.Failed -> ShareUiState.Failed(url, result.reason, result.httpCode)
            }
        }
    }
}

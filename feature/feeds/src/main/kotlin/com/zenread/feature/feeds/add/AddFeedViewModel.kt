package com.zenread.feature.feeds.add

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.feeds.db.FeedFolderEntity
import com.zenread.data.feeds.discovery.DiscoveryResult
import com.zenread.data.feeds.discovery.FeedCandidate
import com.zenread.data.feeds.fetch.FetchResult
import com.zenread.data.feeds.rsshub.RssHub
import com.zenread.feature.feeds.data.FeedsGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the add box holds, decided before any network request (docs/feeds.md §4.1, §4.2). */
sealed interface FeedInput {
    data object Blank : FeedInput

    /** An RSSHub route but no instance is set in Settings → Feeds. */
    data object RouteWithoutInstance : FeedInput

    /** An address (site, feed or bare host) or a resolved RSSHub route, to discover. */
    data class Address(val url: String, val fromRoute: Boolean) : FeedInput

    companion object {
        fun resolve(input: String, rssHubInstance: String): FeedInput {
            val text = input.trim()
            if (text.isEmpty()) return Blank
            if (RssHub.isRoute(text)) {
                val url = RssHub.resolve(rssHubInstance, text) ?: return RouteWithoutInstance
                return Address(url, fromRoute = true)
            }
            return Address(text, fromRoute = false)
        }
    }
}

sealed interface AddFeedState {
    data object Idle : AddFeedState

    data object Searching : AddFeedState

    data class Found(val candidates: List<FeedCandidate>) : AddFeedState

    data object NotFound : AddFeedState

    data object NeedsRssHubInstance : AddFeedState

    data class Failed(val reason: FetchResult.Reason, val httpCode: Int?) : AddFeedState
}

/** Add a subscription: discover → choose a candidate and folders → subscribe → refresh it. */
@HiltViewModel
class AddFeedViewModel @Inject constructor(
    private val gateway: FeedsGateway,
) : ViewModel() {
    private val _state = MutableStateFlow<AddFeedState>(AddFeedState.Idle)
    val state: StateFlow<AddFeedState> = _state.asStateFlow()

    private val _selectedFolders = MutableStateFlow<Set<Long>>(emptySet())
    val selectedFolders: StateFlow<Set<Long>> = _selectedFolders.asStateFlow()

    val folders: StateFlow<List<FeedFolderEntity>> = gateway.observeFolders()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Addresses already subscribed, to mark candidates. */
    val subscribedUrls: StateFlow<Set<String>> = gateway.observeFeeds()
        .map { feeds -> feeds.map { it.feed.url }.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    private val _subscribing = MutableStateFlow(false)
    val subscribing: StateFlow<Boolean> = _subscribing.asStateFlow()

    private val done = Channel<Long>(Channel.BUFFERED)

    /** Emits the feed id once subscribed. */
    val subscribed: Flow<Long> = done.receiveAsFlow()

    private var search: Job? = null

    fun find(input: String) {
        search?.cancel()
        search = viewModelScope.launch {
            val resolved = FeedInput.resolve(input, gateway.settings.first().rssHubInstance)
            when (resolved) {
                FeedInput.Blank -> _state.value = AddFeedState.Idle
                FeedInput.RouteWithoutInstance -> _state.value = AddFeedState.NeedsRssHubInstance
                is FeedInput.Address -> {
                    _state.value = AddFeedState.Searching
                    _state.value = try {
                        when (val result = gateway.find(resolved.url)) {
                            is DiscoveryResult.Found -> AddFeedState.Found(result.candidates)
                            DiscoveryResult.NotFound -> AddFeedState.NotFound
                            is DiscoveryResult.Failed -> AddFeedState.Failed(result.failure.reason, result.failure.httpCode)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AddFeedState.Failed(FetchResult.Reason.NETWORK, null)
                    }
                }
            }
        }
    }

    fun toggleFolder(folderId: Long) {
        _selectedFolders.update { if (folderId in it) it - folderId else it + folderId }
    }

    fun createFolder(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val id = gateway.createFolder(name)
            _selectedFolders.update { it + id }
        }
    }

    fun subscribe(candidate: FeedCandidate) {
        if (_subscribing.value) return
        _subscribing.value = true
        viewModelScope.launch {
            try {
                val id = gateway.subscribe(candidate, _selectedFolders.value)
                gateway.refreshInBackground(listOf(id))
                done.send(id)
            } finally {
                _subscribing.value = false
            }
        }
    }
}

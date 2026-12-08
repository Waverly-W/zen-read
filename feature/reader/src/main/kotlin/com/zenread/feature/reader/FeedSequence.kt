package com.zenread.feature.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.model.FeedArticle
import com.zenread.core.model.FeedArticleNavigator
import com.zenread.core.model.FeedNeighbours
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Optional
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 「上一篇 / 下一篇」 for an article opened from the 「订阅」 list; see [FeedSequenceViewModel]. */
data class FeedSequenceState(
    /** Null when the article is not in a list the reader can move through: no buttons. */
    val neighbours: FeedNeighbours? = null,
    /** The next or previous article is being opened (its page may be fetched first). */
    val opening: Boolean = false,
)

/** What moving to another article led to. */
sealed interface FeedSequenceEvent {
    data class Open(val article: FeedArticle) : FeedSequenceEvent

    /** Nothing could be opened in that direction. */
    data object Failed : FeedSequenceEvent
}

/**
 * Moves from the article of feed item [feedItemId] to the one before or after it in the 「订阅」
 * list it was opened from (docs/feeds.md §8.1), through `feature:feeds`'s [FeedArticleNavigator].
 * Items that cannot be opened (no web address) are skipped. The screen replaces itself with the
 * article in [FeedSequenceEvent.Open], so back still returns to the list.
 */
@HiltViewModel(assistedFactory = FeedSequenceViewModel.Factory::class)
class FeedSequenceViewModel @AssistedInject constructor(
    @Assisted private val feedItemId: Long,
    navigator: Optional<FeedArticleNavigator>,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(feedItemId: Long): FeedSequenceViewModel
    }

    private val navigator: FeedArticleNavigator? = navigator.orElse(null)

    private val _state = MutableStateFlow(FeedSequenceState(neighbours = this.navigator?.neighbours(feedItemId)))
    val state: StateFlow<FeedSequenceState> = _state.asStateFlow()

    private val _events = Channel<FeedSequenceEvent>(Channel.BUFFERED)
    val events: Flow<FeedSequenceEvent> = _events.receiveAsFlow()

    fun previous() = move { it.previous }

    fun next() = move { it.next }

    private fun move(step: (FeedNeighbours) -> Long?) {
        val navigator = navigator ?: return
        if (_state.value.opening) return
        val first = _state.value.neighbours?.let(step) ?: return
        _state.update { it.copy(opening = true) }
        viewModelScope.launch {
            try {
                var candidate: Long? = first
                repeat(MAX_SKIPPED) {
                    val id = candidate ?: return@repeat
                    val article = try {
                        navigator.open(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                    if (article != null) {
                        _events.send(FeedSequenceEvent.Open(article))
                        return@launch
                    }
                    candidate = navigator.neighbours(id)?.let(step)
                }
                _events.send(FeedSequenceEvent.Failed)
            } finally {
                _state.update { it.copy(opening = false) }
            }
        }
    }

    private companion object {
        /** Items without a web address are skipped, up to this many in a row. */
        const val MAX_SKIPPED = 5
    }
}

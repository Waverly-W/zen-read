package com.zenread.feature.review

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import com.zenread.data.review.ReviewCandidate
import com.zenread.data.review.ReviewFeedback
import com.zenread.data.review.ReviewFilter
import com.zenread.data.review.ReviewRepository
import com.zenread.data.review.ReviewSession
import com.zenread.data.review.ReviewThemes
import com.zenread.data.review.ReviewUndo
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import com.zenread.core.datastore.HighlightColorNamesRepository

/**
 * The review page. All fields null is today's daily review; otherwise a theme review of one
 * book, one highlight color or one annotation tag.
 */
@Serializable
data class DailyReviewKey(val bookId: Long? = null, val color: String? = null, val tag: String? = null) : NavKey {
    val filter: ReviewFilter get() = ReviewFilter(bookId = bookId, color = color, tags = setOfNotNull(tag))
}

/** Shown in a snackbar after an answer; [undo] puts it back. */
data class AnswerNotice(val feedback: ReviewFeedback, val undo: ReviewUndo)

@HiltViewModel(assistedFactory = DailyReviewViewModel.Factory::class)
class DailyReviewViewModel @AssistedInject constructor(
    @Assisted val filter: ReviewFilter,
    private val repository: ReviewRepository,
    private val speaker: ReviewSpeaker,
    colorNames: HighlightColorNamesRepository,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(filter: ReviewFilter): DailyReviewViewModel
    }

    /** Null while loading. */
    val session: StateFlow<ReviewSession?> = repository.observeSession(filter)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val speaking: StateFlow<String?> = speaker.speaking

    /** The reader's own names for highlight colors (RRGGBB upper case → name). */
    val colorNames: StateFlow<Map<String, String>> = colorNames.names
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _themes = MutableStateFlow<ReviewThemes?>(null)
    val themes: StateFlow<ReviewThemes?> = _themes.asStateFlow()

    private val _notices = MutableSharedFlow<AnswerNotice>(extraBufferCapacity = 1)
    val notices: SharedFlow<AnswerNotice> = _notices.asSharedFlow()

    /**
     * Cards answered on this page. The card stays on screen until the session reloads, so a
     * quick second tap must not answer it twice (and, say, move its level up by two).
     */
    private val answered = mutableSetOf<String>()

    fun answer(candidate: ReviewCandidate, feedback: ReviewFeedback) {
        if (!answered.add(candidate.uuid)) return
        speaker.stop()
        viewModelScope.launch {
            val undo = repository.answer(filter, candidate.uuid, feedback)
            if (feedback != ReviewFeedback.NEXT) _notices.tryEmit(AnswerNotice(feedback, undo))
        }
    }

    fun undo(undo: ReviewUndo) {
        viewModelScope.launch {
            repository.undo(undo)
            answered.remove(undo.uuid)
        }
    }

    fun toggleSpeech(candidate: ReviewCandidate) {
        if (speaker.speaking.value == candidate.uuid) speaker.stop() else speaker.speak(viewModelScope, candidate.uuid, candidate.body)
    }

    fun stopSpeech() = speaker.stop()

    fun loadThemes() {
        viewModelScope.launch { _themes.value = repository.themes() }
    }

    override fun onCleared() {
        speaker.release()
    }
}

/** Today's daily review for the entry card on the notes page. */
@HiltViewModel
class DailyReviewEntryViewModel @javax.inject.Inject constructor(repository: ReviewRepository) : ViewModel() {
    val session: StateFlow<ReviewSession?> = repository.observeSession(ReviewFilter.ALL)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

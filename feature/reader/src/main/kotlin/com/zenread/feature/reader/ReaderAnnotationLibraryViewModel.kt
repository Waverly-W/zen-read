package com.zenread.feature.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.datastore.HighlightColorNamesRepository
import com.zenread.data.library.AnnotationRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * The annotation library's parts the reader shows (docs/annotation-library.md): existing tags
 * to suggest in the note editor and the reader's highlight color names. Kept out of
 * [ReaderViewModel] so the reader's own state stays as it was.
 */
@HiltViewModel
class ReaderAnnotationLibraryViewModel @Inject constructor(
    annotations: AnnotationRepository,
    colorNames: HighlightColorNamesRepository,
) : ViewModel() {
    /** Tag names in use, most used first. */
    val knownTags: StateFlow<List<String>> = annotations.observeTagNames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** RRGGBB → the reader's name for that highlight color. */
    val colorNames: StateFlow<Map<String, String>> = colorNames.names
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
}

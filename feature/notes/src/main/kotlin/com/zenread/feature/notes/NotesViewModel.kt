package com.zenread.feature.notes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.datastore.HighlightColorNamesRepository
import com.zenread.core.model.Annotation
import com.zenread.core.model.AnnotationFilter
import com.zenread.data.library.AnnotationMarkdown
import com.zenread.data.library.AnnotationRepository
import com.zenread.data.library.BookRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The annotation whose note and tags are being edited; [focusTags] opens with the tag field focused. */
data class EditRequest(val annotation: Annotation, val focusTags: Boolean = false)

@HiltViewModel
class NotesViewModel @Inject constructor(
    books: BookRepository,
    private val annotations: AnnotationRepository,
    private val colorNameStore: HighlightColorNamesRepository,
) : ViewModel() {

    private val filter = MutableStateFlow(AnnotationFilter())

    /**
     * The notes list after search and filters, with the filter choices; null while loading.
     * Private books are left out (their notes are still in the reader).
     */
    val library: StateFlow<NotesLibrary?> =
        combine(books.observeBooks(), annotations.observeAll(), filter, NotesLibrary::build)
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Every tag name in use (including private books), most used first, for suggestions. */
    val knownTags: StateFlow<List<String>> = annotations.observeTagNames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The reader's names for highlight colors, RRGGBB → name. */
    val colorNames: StateFlow<Map<String, String>> = colorNameStore.names
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _editing = MutableStateFlow<EditRequest?>(null)
    val editing: StateFlow<EditRequest?> = _editing.asStateFlow()

    // --- Search and filters ---------------------------------------------------------------------

    fun setQuery(query: String) = filter.update { it.copy(query = query) }

    fun toggleBook(id: Long) = filter.update { it.copy(bookIds = it.bookIds.toggle(id)) }

    fun toggleColor(hex: String) = filter.update { it.copy(colors = it.colors.toggle(hex.uppercase())) }

    fun toggleTag(tag: String) = filter.update { current ->
        val existing = current.tags.firstOrNull { it.equals(tag, ignoreCase = true) }
        current.copy(tags = if (existing != null) current.tags - existing else current.tags + tag)
    }

    /** Shows only this tag (from a tag chip on a card). */
    fun showTag(tag: String) = filter.update { it.copy(tags = setOf(tag)) }

    fun setNotesOnly(notesOnly: Boolean) = filter.update { it.copy(notesOnly = notesOnly) }

    /** Clears every filter but keeps the search text. */
    fun clearFilters() = filter.update { AnnotationFilter(query = it.query) }

    // --- Editing ---------------------------------------------------------------------------------

    fun edit(annotation: Annotation, focusTags: Boolean = false) {
        _editing.value = EditRequest(annotation, focusTags)
    }

    fun dismissEditor() {
        _editing.value = null
    }

    fun save(annotation: Annotation, note: String, tags: List<String>) {
        viewModelScope.launch {
            annotations.setNoteAndTags(annotation.id, note, tags)
            _editing.value = null
        }
    }

    fun delete(annotation: Annotation) {
        viewModelScope.launch { annotations.delete(annotation.id) }
    }

    fun setColorNames(names: Map<String, String>) {
        viewModelScope.launch { colorNameStore.setNames(names) }
    }

    /** Markdown of what the list shows for this book (all its notes when nothing is filtered). */
    fun markdown(group: BookNotes): String = AnnotationMarkdown.export(group.book, group.annotations)

    fun fileName(group: BookNotes): String = AnnotationMarkdown.fileName(group.book)

    private fun <T> Set<T>.toggle(value: T) = if (value in this) this - value else this + value
}

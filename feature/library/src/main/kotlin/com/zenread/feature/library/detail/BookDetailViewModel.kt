package com.zenread.feature.library.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.common.IoDispatcher
import com.zenread.core.model.AnnotationType
import com.zenread.core.model.Book
import com.zenread.core.model.BookGroup
import com.zenread.data.library.AnnotationRepository
import com.zenread.data.library.BookGroupRepository
import com.zenread.data.library.BookReading
import com.zenread.data.library.BookRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Highlights and notes vs bookmarks of a book. */
data class MarkCounts(val notes: Int, val bookmarks: Int)

sealed interface DetailState {
    data object Loading : DetailState

    /** The book was deleted (here or by sync). */
    data object Gone : DetailState

    /** [fileSize] is null when the file is not on this device (synced, not downloaded yet). */
    data class Shown(val book: Book, val fileSize: Long?) : DetailState
}

@HiltViewModel(assistedFactory = BookDetailViewModel.Factory::class)
class BookDetailViewModel @AssistedInject constructor(
    @Assisted private val bookId: Long,
    private val books: BookRepository,
    private val groupRepository: BookGroupRepository,
    annotations: AnnotationRepository,
    @IoDispatcher io: CoroutineDispatcher,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(bookId: Long): BookDetailViewModel
    }

    val state: StateFlow<DetailState> = books.observeBook(bookId)
        .map { book ->
            if (book == null) {
                DetailState.Gone
            } else {
                DetailState.Shown(book, File(book.filePath).takeIf { it.isFile }?.length())
            }
        }
        .flowOn(io)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DetailState.Loading)

    val reading: StateFlow<BookReading?> = books.observeReading(bookId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val marks: StateFlow<MarkCounts> = annotations.observeForBook(bookId)
        .map { list ->
            val bookmarks = list.count { it.type == AnnotationType.BOOKMARK }
            MarkCounts(notes = list.size - bookmarks, bookmarks = bookmarks)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MarkCounts(0, 0))

    val groups: StateFlow<List<BookGroup>> = groupRepository.observeGroups()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun updateMetadata(title: String, author: String) {
        viewModelScope.launch { books.updateMetadata(bookId, title, author) }
    }

    fun setHidden(hidden: Boolean) {
        viewModelScope.launch { books.setHidden(listOf(bookId), hidden) }
    }

    fun moveToGroup(groupId: String?) {
        viewModelScope.launch { groupRepository.move(listOf(bookId), groupId) }
    }

    fun moveToNewGroup(name: String) {
        viewModelScope.launch {
            val group = runCatching { groupRepository.create(name) }.getOrNull() ?: return@launch
            groupRepository.move(listOf(bookId), group.id)
        }
    }

    fun delete() {
        val book = (state.value as? DetailState.Shown)?.book ?: return
        viewModelScope.launch { books.delete(book) }
    }
}

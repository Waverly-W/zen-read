package com.zenread.feature.library.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.common.IoDispatcher
import com.zenread.core.model.AnnotationType
import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import com.zenread.core.model.BookGroup
import com.zenread.data.ai.comments.CommentsRepository
import com.zenread.data.ai.settings.AiSettingsRepository
import com.zenread.data.library.AnnotationRepository
import com.zenread.data.library.BookGroupRepository
import com.zenread.data.library.BookFileState
import com.zenread.data.library.BookReading
import com.zenread.data.library.BookRepository
import com.zenread.data.library.chapters.BookRechapter
import com.zenread.data.library.export.BookExporter
import com.zenread.data.library.export.ExportException
import com.zenread.data.library.export.ExportFormat
import com.zenread.data.library.export.ExportTarget
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The book's AI reader-comment switch (docs/ai-comments.md §11.2). */
data class BookCommentsPanel(val enabled: Boolean, val configured: Boolean, val lookahead: Int)

/** Highlights and notes vs bookmarks of a book. */
data class MarkCounts(val notes: Int, val bookmarks: Int)

/** An export in progress: sections converted so far ([total] 0 while starting or copying). */
data class ExportProgress(val format: ExportFormat, val done: Int, val total: Int)

sealed interface ExportEvent {
    /** Ask the user where to save, with this suggested name and type. */
    data class ChooseFile(val target: ExportTarget) : ExportEvent
    data object Done : ExportEvent
    data class Failed(val reason: ExportException.Reason) : ExportEvent
}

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
    private val comments: CommentsRepository,
    private val exporter: BookExporter,
    private val rechapter: BookRechapter,
    aiSettings: AiSettingsRepository,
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

    /** Whether this is a book made from a TXT, whose chapters can be redone (docs/txt-chapters.md). */
    val canRechapter: StateFlow<Boolean> = state
        .map { (it as? DetailState.Shown)?.takeIf { shown -> shown.fileSize != null }?.book }
        .distinctUntilChangedBy { it?.filePath }
        .map { book -> book != null && rechapter.canRedo(book) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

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

    /** Null hides the section (comments off globally or no text to comment on). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val commentsPanel: StateFlow<BookCommentsPanel?> = state.flatMapLatest { detail ->
        val book = (detail as? DetailState.Shown)?.book ?: return@flatMapLatest flowOf(null)
        if (book.format == BookFormat.CBZ) return@flatMapLatest flowOf(null)
        combine(aiSettings.settings, comments.observeBook(book.fileHash)) { ai, row ->
            val options = ai.comments.sanitized()
            if (!options.enabled) {
                null
            } else {
                BookCommentsPanel(
                    enabled = row?.enabled == true,
                    configured = ai.resolvedCommentModel != null,
                    lookahead = row?.lookahead ?: options.lookahead,
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setCommentsEnabled(enabled: Boolean) {
        val book = (state.value as? DetailState.Shown)?.book ?: return
        viewModelScope.launch { comments.setEnabled(book.id, book.fileHash, enabled) }
    }

    fun setCommentsLookahead(lookahead: Int) {
        val book = (state.value as? DetailState.Shown)?.book ?: return
        viewModelScope.launch { comments.setLookahead(book.fileHash, lookahead) }
    }

    fun clearComments() {
        val book = (state.value as? DetailState.Shown)?.book ?: return
        viewModelScope.launch { comments.clearGenerated(book.fileHash) }
    }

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

    private val _export = MutableStateFlow<ExportProgress?>(null)

    /** The export running now, for the progress dialog. */
    val export: StateFlow<ExportProgress?> = _export.asStateFlow()

    private val _exportEvents = Channel<ExportEvent>(Channel.BUFFERED)
    val exportEvents = _exportEvents.receiveAsFlow()

    private var exportFormat: ExportFormat? = null
    private var exportJob: Job? = null

    /** First step of an export: work out the file name, then ask where to save it. */
    fun chooseExportFile(format: ExportFormat) {
        val shown = state.value as? DetailState.Shown ?: return
        if (exportJob?.isActive == true) return
        exportJob = viewModelScope.launch {
            // Synced from another device and not downloaded yet: fetch it before the save dialog.
            if (shown.fileSize == null) {
                _export.value = ExportProgress(format, 0, 0)
                val state = try {
                    books.ensureFile(shown.book)
                } finally {
                    _export.value = null
                }
                if (state != BookFileState.AVAILABLE) {
                    _exportEvents.send(ExportEvent.Failed(ExportException.Reason.MISSING_FILE))
                    return@launch
                }
            }
            exportFormat = format
            _exportEvents.send(ExportEvent.ChooseFile(exporter.target(shown.book, format)))
        }
    }

    /** The user picked [destination] (null: they backed out of the save dialog). */
    fun export(destination: Uri?) {
        val book = (state.value as? DetailState.Shown)?.book ?: return
        val format = exportFormat ?: return
        exportFormat = null
        if (destination == null || exportJob?.isActive == true) return
        _export.value = ExportProgress(format, 0, 0)
        exportJob = viewModelScope.launch {
            try {
                exporter.export(book, format, destination) { done, total -> _export.value = ExportProgress(format, done, total) }
                _exportEvents.send(ExportEvent.Done)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ExportException) {
                _exportEvents.send(ExportEvent.Failed(e.reason))
            } finally {
                _export.value = null
            }
        }
    }

    fun cancelExport() {
        exportJob?.cancel()
    }

    fun delete() {
        val book = (state.value as? DetailState.Shown)?.book ?: return
        viewModelScope.launch { books.delete(book) }
    }
}

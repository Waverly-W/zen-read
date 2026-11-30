package com.zenread.feature.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zenread.core.datastore.ComicSettingsRepository
import com.zenread.core.model.BookFormat
import com.zenread.data.library.BookRepository
import com.zenread.feature.reader.comic.ComicReaderScreen
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Which reader opens a book (docs/comic-reader.md §10). */
enum class ReaderKind { WEBVIEW, COMIC }

/**
 * CBZ opens in the native comic reader unless the user turned on the legacy reader (§2);
 * everything else, and a book that no longer exists (the WebView reader shows the error), in
 * the WebView reader.
 */
fun readerKindFor(format: BookFormat?, useLegacyComicReader: Boolean): ReaderKind =
    if (format == BookFormat.CBZ && !useLegacyComicReader) ReaderKind.COMIC else ReaderKind.WEBVIEW

/** Looks up the book's format once and picks its reader. */
@HiltViewModel(assistedFactory = ReaderRouteViewModel.Factory::class)
class ReaderRouteViewModel @AssistedInject constructor(
    @Assisted bookId: Long,
    books: BookRepository,
    comicSettings: ComicSettingsRepository,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(bookId: Long): ReaderRouteViewModel
    }

    private val _kind = MutableStateFlow<ReaderKind?>(null)

    /** Null while the book is being looked up. Decided once: changing the setting applies next time. */
    val kind: StateFlow<ReaderKind?> = _kind.asStateFlow()

    init {
        viewModelScope.launch {
            val format = books.getBook(bookId)?.format
            val legacy = format == BookFormat.CBZ && comicSettings.settings.first().useLegacyReader
            _kind.value = readerKindFor(format, legacy)
        }
    }
}

/**
 * The reader entry for [ReaderKey]: the native comic reader for CBZ, the WebView reader for
 * everything else. Draws only a background while the book's format is looked up.
 */
@Composable
fun ReaderRoute(
    bookId: Long,
    openAt: String?,
    onBack: () -> Unit,
    viewModel: ReaderRouteViewModel = hiltViewModel<ReaderRouteViewModel, ReaderRouteViewModel.Factory>(
        key = "reader-route-$bookId",
        creationCallback = { it.create(bookId) },
    ),
) {
    val kind by viewModel.kind.collectAsStateWithLifecycle()
    when (kind) {
        ReaderKind.COMIC -> ComicReaderScreen(bookId = bookId, openAt = openAt, onBack = onBack)
        ReaderKind.WEBVIEW -> ReaderScreen(bookId = bookId, openAt = openAt, onBack = onBack)
        null -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
    }
}

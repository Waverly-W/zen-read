package com.zenread.feature.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.zenread.core.datastore.ComicSettingsRepository
import com.zenread.core.model.ArticlePreview
import com.zenread.core.model.FeedArticle
import com.zenread.core.model.BookFormat
import com.zenread.data.library.BookRepository
import com.zenread.data.library.ComicBookSettingsRepository
import com.zenread.feature.reader.comic.ComicReaderScreen
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Which reader opens a book (docs/comic-reader.md §10). */
enum class ReaderKind { WEBVIEW, COMIC }

/**
 * CBZ opens in the native comic reader unless the user turned on the legacy reader (§2); a PDF
 * the user chose to read as a comic ([pdfAsComic]) too. Everything else, and a book that no
 * longer exists (the WebView reader shows the error), opens in the WebView reader.
 */
fun readerKindFor(format: BookFormat?, useLegacyComicReader: Boolean, pdfAsComic: Boolean = false): ReaderKind =
    when {
        format == BookFormat.CBZ && !useLegacyComicReader -> ReaderKind.COMIC
        format == BookFormat.PDF && pdfAsComic -> ReaderKind.COMIC
        else -> ReaderKind.WEBVIEW
    }

/**
 * Looks up the book's format once and picks its reader. A PDF follows its 「按漫画阅读」 flag
 * while open, so the readers' switches take effect at once.
 *
 * Each reader keeps its ViewModels in its own [ViewModelStore] held here: switching readers
 * clears the old one (saving its position and stopping its reading timer), so a later switch
 * back starts fresh instead of reusing a reader left at an old page.
 */
@HiltViewModel(assistedFactory = ReaderRouteViewModel.Factory::class)
class ReaderRouteViewModel @AssistedInject constructor(
    @Assisted bookId: Long,
    books: BookRepository,
    comicSettings: ComicSettingsRepository,
    bookSettings: ComicBookSettingsRepository,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(bookId: Long): ReaderRouteViewModel
    }

    private val _kind = MutableStateFlow<ReaderKind?>(null)

    /** Null while the book is being looked up. The legacy setting applies next time. */
    val kind: StateFlow<ReaderKind?> = _kind.asStateFlow()

    private val stores = HashMap<ReaderKind, ViewModelStore>()

    init {
        viewModelScope.launch {
            val format = books.getBook(bookId)?.format
            if (format == BookFormat.PDF) {
                bookSettings.observe(bookId).map { it.pdfAsComic }.distinctUntilChanged().collect { asComic ->
                    _kind.value = readerKindFor(format, useLegacyComicReader = false, pdfAsComic = asComic)
                }
            } else {
                val legacy = format == BookFormat.CBZ && comicSettings.settings.first().useLegacyReader
                _kind.value = readerKindFor(format, legacy)
            }
        }
    }

    /** The store for [kind]'s reader. Main thread only. */
    fun storeFor(kind: ReaderKind): ViewModelStore = stores.getOrPut(kind) { ViewModelStore() }

    /** Clears the stores of readers other than [kind], once the switch to [kind] is on screen. */
    fun releaseOthers(kind: ReaderKind) {
        stores.keys.filter { it != kind }.forEach { stores.remove(it)?.clear() }
    }

    override fun onCleared() {
        stores.values.forEach { it.clear() }
        stores.clear()
    }
}

/**
 * The reader entry for [ReaderKey]: the native comic reader for CBZ (and PDFs read as comics),
 * the WebView reader for everything else. Draws only a background while the format is looked up.
 */
@Composable
fun ReaderRoute(
    bookId: Long,
    openAt: String?,
    onBack: () -> Unit,
    /** A web article to preview (docs/feeds.md §8); [bookId] is then 0 and the WebView reader opens. */
    preview: ArticlePreview? = null,
    /** The preview was saved as a book; see [ReaderScreen]. */
    onPromoted: (bookId: Long, cfi: String?) -> Unit = { _, _ -> },
    /** The 「订阅」 item being read, for 「上一篇 / 下一篇」; see [ReaderScreen]. */
    feedItemId: Long? = null,
    onOpenFeedArticle: (FeedArticle) -> Unit = {},
    /** Another book was opened from the reader; see [ReaderScreen]. */
    onOpenBook: (bookId: Long, cfi: String?) -> Unit = { _, _ -> },
    /** 重新分章 was chosen for the open book; see [ReaderScreen]. */
    onRechapter: (bookId: Long) -> Unit = {},
    viewModel: ReaderRouteViewModel = hiltViewModel<ReaderRouteViewModel, ReaderRouteViewModel.Factory>(
        key = "reader-route-$bookId",
        creationCallback = { it.create(bookId) },
    ),
) {
    val kind by viewModel.kind.collectAsStateWithLifecycle()
    val current = kind
    if (current == null) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "ReaderRoute needs a ViewModelStoreOwner" }
    val owner = remember(current, parent) { ReaderStoreOwner(viewModel.storeFor(current), parent) }
    // After the old reader has left the composition, so its disposal still sees live ViewModels.
    LaunchedEffect(current) { viewModel.releaseOthers(current) }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
        when (current) {
            ReaderKind.COMIC -> ComicReaderScreen(bookId = bookId, openAt = openAt, onBack = onBack)
            ReaderKind.WEBVIEW -> ReaderScreen(
                bookId = bookId,
                openAt = openAt,
                onBack = onBack,
                preview = preview,
                onPromoted = onPromoted,
                feedItemId = feedItemId,
                onOpenFeedArticle = onOpenFeedArticle,
                onOpenBook = onOpenBook,
                onRechapter = onRechapter,
            )
        }
    }
}

/** One reader's ViewModels: its own store, with the nav entry's factory and extras for Hilt. */
private class ReaderStoreOwner(
    override val viewModelStore: ViewModelStore,
    parent: ViewModelStoreOwner,
) : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {
    private val defaults = parent as? HasDefaultViewModelProviderFactory
    override val defaultViewModelProviderFactory: ViewModelProvider.Factory =
        defaults?.defaultViewModelProviderFactory ?: ViewModelProvider.NewInstanceFactory()
    override val defaultViewModelCreationExtras: CreationExtras =
        defaults?.defaultViewModelCreationExtras ?: CreationExtras.Empty
}

package com.zenread.feature.reader.tts

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.model.Book
import com.zenread.reader.engine.ReaderController
import kotlinx.coroutines.flow.Flow

/** What the reader screen needs from read-aloud. */
@Stable
internal class ReaderTtsHandle(
    /** Read-aloud is playing or paused on this book. */
    val active: Boolean,
    /** Starts reading from the visible page. */
    val start: () -> Unit,
    /** Starts reading from a CFI, e.g. the current selection. */
    val startFrom: (String) -> Unit,
)

/**
 * Connects the reader's page to the read-aloud session: builds the WebView text source,
 * re-binds it after a configuration change, tells the page when the app goes to the
 * background.
 *
 * No notification permission is asked for: the playback notification belongs to a media
 * session, which Android 13+ shows without POST_NOTIFICATIONS.
 */
@Composable
internal fun rememberReaderTts(
    book: Book?,
    page: ReaderController?,
    pageReady: Boolean,
    chapters: Flow<String>,
    viewModel: ReaderTtsViewModel,
): ReaderTtsHandle {
    val context = LocalContext.current
    val state = viewModel.state.collectAsStateWithLifecycle()
    val bookId = book?.id
    // derivedStateOf: the caller (the whole reader screen) recomposes only when this flips, not on
    // every sentence or sleep-timer tick of the playback state.
    val active by remember(bookId) {
        derivedStateOf { state.value.active && bookId != null && state.value.book?.bookId == bookId }
    }

    val source = remember(page, bookId) {
        if (page != null && bookId != null) WebViewTtsSource(bookId, page) else null
    }

    // Read aloud may have continued after this book's reader last closed; take it back. Runs
    // before the page is ready, so the session is waiting for it like after a rotation.
    LaunchedEffect(bookId) {
        if (bookId != null) viewModel.takeBack(bookId)
    }

    // A rebuilt page (rotation, theme change) picks up a session left by the previous one.
    LaunchedEffect(source, pageReady) {
        if (source != null && pageReady) viewModel.attach(source)
    }
    val bookForHandover by rememberUpdatedState(book)
    DisposableEffect(source) {
        onDispose {
            if (source != null) {
                source.dispose()
                val changingConfig = (context as? Activity)?.isChangingConfigurations == true
                val handedOver = !changingConfig &&
                    bookForHandover?.let { viewModel.continueInBackground(it, source) } == true
                if (!handedOver) viewModel.detach(source, resumable = changingConfig)
            }
        }
    }

    // In the background the page cannot lay out: stop drawing the highlight, keep the cursor.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, source) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> source?.setBackground(false)
                Lifecycle.Event.ON_STOP -> source?.setBackground(true)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(page, active) { page?.keepRendererAlive(active) }

    LaunchedEffect(chapters, bookId) {
        if (bookId != null) chapters.collect { viewModel.onChapter(bookId, it) }
    }

    val currentBook by rememberUpdatedState(book)
    val currentSource by rememberUpdatedState(source)
    val request = { cfi: String? ->
        val b = currentBook
        val s = currentSource
        if (b != null && s != null) viewModel.start(s, b, cfi)
    }
    return ReaderTtsHandle(active = active, start = { request(null) }, startFrom = { request(it) })
}

package com.zenread.feature.reader.lookup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.reader.engine.Cfi
import com.zenread.reader.engine.ReaderController
import com.zenread.reader.engine.ReaderEvent

/** Which lookup sheets the reader shows. Kept by the reader screen. */
@Stable
class ReaderLookupState {
    var request by mutableStateOf<LookupRequest?>(null)
        private set
    var glossaryOpen by mutableStateOf(false)

    /** Looks up a selection; the selection is also the boundary nothing after which is used. */
    fun lookUpSelection(text: String, selectionCfi: String, chapterTitle: String?) {
        if (text.isBlank()) return
        request = LookupRequest(text.trim(), selectionCfi, selectionCfi, chapterTitle)
    }

    fun close() {
        request = null
    }

    fun closeAll() {
        request = null
        glossaryOpen = false
    }

    internal fun lookUpAtPage(term: String, pageCfi: String, chapterTitle: String?) {
        request = LookupRequest(term, pageCfi, null, chapterTitle)
    }
}

@Composable
fun rememberReaderLookupState(): ReaderLookupState = remember { ReaderLookupState() }

/** Shows the lookup and glossary sheets for [state] over the reader page. */
@Composable
internal fun ReaderLookupHost(
    bookId: Long,
    state: ReaderLookupState,
    controller: ReaderController?,
    location: ReaderEvent.Relocated?,
    onJump: (cfi: String) -> Unit,
) {
    val request = state.request
    if (request == null && !state.glossaryOpen) return
    val viewModel = hiltViewModel<LookupViewModel, LookupViewModel.Factory>(
        key = "lookup-$bookId",
        creationCallback = { it.create(bookId) },
    )
    val currentController by rememberUpdatedState(controller)
    DisposableEffect(viewModel) {
        viewModel.page = ControllerLookupPage { currentController }
        onDispose { viewModel.page = null }
    }
    val configured by viewModel.configured.collectAsStateWithLifecycle()
    // The page start: the glossary and lookups from it never read past it.
    val pageCfi = location?.cfi?.let(Cfi::collapseToStart)
    val fraction = location?.fraction ?: 0f

    if (state.glossaryOpen) {
        val glossary by viewModel.glossary.collectAsStateWithLifecycle()
        LaunchedEffect(Unit) { pageCfi?.let { viewModel.openGlossary(it, fraction) } }
        GlossarySheet(
            state = glossary,
            configured = configured,
            currentFraction = fraction,
            onRefresh = { pageCfi?.let { viewModel.refreshGlossary(it, fraction) } },
            onLookUp = { entry -> pageCfi?.let { state.lookUpAtPage(entry.name, it, location?.chapterTitle) } },
            onDismiss = {
                viewModel.closeGlossary()
                state.glossaryOpen = false
            },
        )
    }

    if (request != null) {
        LaunchedEffect(request.token) { viewModel.lookUp(request) }
        val lookup by viewModel.lookup.collectAsStateWithLifecycle()
        lookup?.takeIf { it.request.token == request.token }?.let { current ->
            LookupSheet(
                state = current,
                configured = configured,
                onJump = onJump,
                onRetry = viewModel::retry,
                onDismiss = {
                    viewModel.closeLookup()
                    state.close()
                },
            )
        }
    }
}

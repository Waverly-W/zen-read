package com.zenread.feature.reader.comic

import androidx.compose.animation.AnimatedVisibility
import com.zenread.feature.reader.aids.comicPagesLeft
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.designsystem.theme.isAppInDarkTheme
import com.zenread.core.model.BookFormat
import com.zenread.core.model.ComicBackground
import com.zenread.core.model.ComicBookSettings
import com.zenread.core.model.ComicReadingMode
import com.zenread.core.model.ComicTapAction
import com.zenread.core.model.ComicTapScheme
import com.zenread.core.model.PageTurnSpeed
import com.zenread.core.model.ReaderSettings
import com.zenread.feature.reader.ImmersiveSystemBars
import com.zenread.feature.reader.KeepScreenOn
import com.zenread.feature.reader.R
import com.zenread.feature.reader.ReaderError
import com.zenread.feature.reader.ReaderErrorState
import com.zenread.feature.reader.ReturnChip
import com.zenread.feature.reader.VolumeKeyPaging
import com.zenread.feature.reader.stats.ReadingTimeLifecycle
import com.zenread.reader.comic.comicTapAction
import com.zenread.reader.comic.doublePages
import com.zenread.reader.comic.render.ComicPagedViewer
import com.zenread.reader.comic.render.ComicWebtoonViewer
import com.zenread.reader.comic.render.rememberComicImageLoader
import com.zenread.reader.comic.render.ComicPagedState
import com.zenread.reader.comic.render.rememberComicPagedState
import com.zenread.reader.comic.render.rememberComicSourceKey
import com.zenread.reader.comic.render.rememberComicWebtoonState
import kotlinx.coroutines.launch

/** How far a webtoon tap or key scrolls, in screen heights (§8.1). */
private const val WEBTOON_SCREEN_STEP = 0.85f

/**
 * The native comic reader (docs/comic-reader.md §11), opened by [com.zenread.feature.reader.ReaderRoute]
 * for CBZ books.
 */
@Composable
fun ComicReaderScreen(
    bookId: Long,
    openAt: String?,
    onBack: () -> Unit,
    viewModel: ComicReaderViewModel = hiltViewModel<ComicReaderViewModel, ComicReaderViewModel.Factory>(
        key = "comic-reader-$bookId-$openAt",
        creationCallback = { it.create(bookId, openAt) },
    ),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val global by viewModel.globalSettings.collectAsStateWithLifecycle()
    val bookSettings by viewModel.bookSettings.collectAsStateWithLifecycle()
    val readerSettings by viewModel.readerSettings.collectAsStateWithLifecycle()
    val source by viewModel.source.collectAsStateWithLifecycle()
    val sizes by viewModel.sizes.collectAsStateWithLifecycle()
    val bookmark by viewModel.currentBookmark.collectAsStateWithLifecycle()
    val isPdf = state.book?.format == BookFormat.PDF

    val background = comicBackgroundColor(settings?.background ?: ComicBackground.AUTO, isAppInDarkTheme())
    ImmersiveSystemBars(showBars = state.chromeVisible, darkPage = background.luminance() < 0.5f)
    ReadingTimeLifecycle(viewModel.readingTime)
    // A webtoon position waits 500 ms before it is saved; going to the background saves it now.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { viewModel.flushProgress() }
    KeepScreenOn(
        minutes = readerSettings?.screenOnMinutes ?: ReaderSettings.SCREEN_ON_SYSTEM,
        interactions = state.interactions,
    )

    var sheetOpen by remember { mutableStateOf(false) }
    // Shows the tap zones again after they were changed in the sheet.
    var previewTapZones by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val comic = source
    val effective = settings
    val webtoon = effective?.readingMode == ComicReadingMode.WEBTOON
    val turnSpeed = readerSettings?.pageTurnSpeed ?: PageTurnSpeed.STANDARD
    val rightToLeft = effective?.readingMode == ComicReadingMode.PAGED_RTL

    Box(Modifier.fillMaxSize().background(background)) {
        // Set by the viewer on screen; read only from event handlers, so it is not snapshot state.
        // Holding it in one remembered object keeps onTap and the key callbacks the same instances
        // across recompositions, so the viewers can skip.
        val turn = remember { TurnHolder() }
        // The paged viewer's state, for the menu's zoom button; null in the webtoon mode.
        var pagedForMenu by remember { mutableStateOf<ComicPagedState?>(null) }
        val chromeVisible by rememberUpdatedState(state.chromeVisible)
        if (comic != null && effective != null) {
            val images = rememberComicImageLoader()
            // One key for both viewers, so switching modes keeps the decoded pages.
            val sourceKey = rememberComicSourceKey(comic)
            val onTap = remember(effective.tapScheme, effective.tapInvert, rightToLeft) {
                { x: Float, y: Float ->
                    when (comicTapAction(x, y, effective.tapScheme, effective.tapInvert, rightToLeft, chromeVisible)) {
                        ComicTapAction.PREV -> turn.turn(false)
                        ComicTapAction.NEXT -> turn.turn(true)
                        ComicTapAction.MENU -> viewModel.setChromeVisible(!chromeVisible)
                    }
                }
            }
            if (webtoon) {
                SideEffect { pagedForMenu = null }
                // Created at the reader's current position, also when switching from a paged mode.
                val webtoonState = rememberComicWebtoonState(state.page, viewModel.currentOffset())
                SideEffect { webtoonState.durationScale = turnSpeed.durationScale }
                turn.turn = { forward ->
                    scope.launch {
                        val moved = webtoonState.scrollByScreen(if (forward) WEBTOON_SCREEN_STEP else -WEBTOON_SCREEN_STEP)
                        if (!moved) viewModel.onInteraction()
                    }
                }
                LaunchedEffect(webtoonState) {
                    viewModel.commands.collect { command ->
                        when (command) {
                            is ComicCommand.GoTo -> webtoonState.goTo(command.page, command.offset)
                        }
                    }
                }
                ComicWebtoonViewer(
                    source = comic,
                    sizes = sizes,
                    gap = effective.webtoonGap,
                    background = background,
                    state = webtoonState,
                    onTap = onTap,
                    onPositionChange = viewModel::onWebtoonPosition,
                    images = images,
                    sourceKey = sourceKey,
                )
            } else {
                val pagedState = rememberComicPagedState(comic.pages.size, state.page)
                SideEffect {
                    pagedForMenu = pagedState
                    pagedState.durationScale = turnSpeed.durationScale
                }
                turn.turn = { forward ->
                    scope.launch {
                        val moved = if (forward) pagedState.next() else pagedState.prev()
                        if (!moved) viewModel.onInteraction()
                    }
                }
                LaunchedEffect(pagedState) {
                    viewModel.commands.collect { command ->
                        when (command) {
                            is ComicCommand.GoTo -> pagedState.goTo(command.page)
                        }
                    }
                }
                ComicPagedViewer(
                    source = comic,
                    sizes = sizes,
                    mode = effective.readingMode,
                    scaleType = effective.scaleType,
                    zoomStart = effective.zoomStart,
                    background = background,
                    state = pagedState,
                    onTap = onTap,
                    onPageChange = viewModel::onPageChange,
                    images = images,
                    sourceKey = sourceKey,
                    doublePage = effective.doublePage,
                    spreadOffset = effective.spreadOffset,
                    infoDoublePages = remember(comic) { comic.comicInfo?.doublePages.orEmpty() },
                )
            }
        }

        VolumeKeyPaging(
            enabled = readerSettings?.volumeKeyPaging == true && comic != null,
            // Down is the next page in reading order, whatever the direction.
            onPrevious = remember(turn) { { turn.turn(false) } },
            onNext = remember(turn) { { turn.turn(true) } },
        )

        AnimatedVisibility(
            visible = state.error == null && !state.ready,
            enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
            exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
            modifier = Modifier.align(Alignment.Center),
        ) {
            LoadingIndicator()
        }
        state.error?.let { error ->
            ReaderErrorState(
                error = error,
                onRetry = if (error == ReaderError.DOWNLOAD_FAILED) viewModel::retryOpen else null,
                onBack = onBack,
                modifier = Modifier.align(Alignment.Center),
                // A PDF the system renderer cannot open (e.g. encrypted) still opens in the PDF reader.
                onOpenAsPdf = viewModel::openAsPdf.takeIf { error == ReaderError.LOAD_FAILED && isPdf },
            )
        }

        ReturnChip(
            point = state.returnPoint,
            visible = !state.chromeVisible,
            onReturn = viewModel::returnToPoint,
            onDismiss = viewModel::dismissReturnPoint,
            label = { stringResource(R.string.comic_return, ComicReading.pageAt(it.fraction, state.pageCount) + 1) },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                .padding(start = 16.dp, end = 16.dp, bottom = 28.dp),
        )

        val paged = pagedForMenu
        val isZoomed = remember(paged) { paged?.let { { it.isZoomed } } }
        val onToggleZoom = remember(paged, viewModel, scope) {
            paged?.let {
                {
                    // Out of the way of the page being zoomed; a tap brings the menu back.
                    viewModel.setChromeVisible(false)
                    scope.launch { it.toggleZoom() }
                    Unit
                }
            }
        }
        ComicReaderChrome(
            visible = state.chromeVisible && state.ready,
            title = state.book?.title.orEmpty(),
            bookmarked = bookmark != null,
            onToggleBookmark = viewModel::toggleBookmark,
            onBack = onBack,
            onOpenSettings = { sheetOpen = true },
            page = state.page,
            pageCount = state.pageCount,
            rightToLeft = rightToLeft,
            onSeek = viewModel::seekTo,
            returnPoint = state.returnPoint,
            onReturn = viewModel::returnToPoint,
            // Reading aids (docs/reading-aids.md): comics only get pages left.
            pagesLeft = comicPagesLeft(readerSettings?.progressInfo, state.page, state.pageCount),
            // Read inside the menu, so zooming does not recompose the whole screen.
            zoomed = isZoomed,
            onToggleZoom = onToggleZoom,
        )

        val globalSettings = global
        val firstRun = globalSettings != null && !globalSettings.tapHintSeen
        if (comic != null && effective != null && effective.tapScheme != ComicTapScheme.DISABLED &&
            !sheetOpen && (firstRun || previewTapZones)
        ) {
            ComicTapHint(
                scheme = effective.tapScheme,
                invert = effective.tapInvert,
                rightToLeft = rightToLeft,
                onDismiss = {
                    previewTapZones = false
                    if (firstRun) viewModel.updateGlobal { it.copy(tapHintSeen = true) }
                },
            )
        }
    }

    val globalSettings = global
    if (sheetOpen && effective != null && globalSettings != null) {
        ComicSettingsSheet(
            settings = effective,
            global = globalSettings,
            hasBookSettings = bookSettings.let { it != null && it != ComicBookSettings(pdfAsComic = it.pdfAsComic) },
            onReadingMode = viewModel::setReadingMode,
            onScaleType = viewModel::setScaleType,
            onDoublePage = viewModel::setDoublePage,
            onSpreadOffset = viewModel::setSpreadOffset,
            onGlobal = { transform ->
                val before = globalSettings
                viewModel.updateGlobal(transform)
                val after = transform(before)
                if (after.tapScheme != before.tapScheme || after.tapInvert != before.tapInvert) previewTapZones = true
            },
            turnSpeed = turnSpeed,
            onTurnSpeed = viewModel::setTurnSpeed,
            onSetDefault = viewModel::setAsDefault,
            onReset = viewModel::resetBookSettings,
            onDismiss = { sheetOpen = false },
            onOpenAsPdf = {
                sheetOpen = false
                viewModel.openAsPdf()
            }.takeIf { isPdf },
        )
    }
}

/** The page background (§6): AUTO follows the app's light or dark theme. */
internal fun comicBackgroundColor(background: ComicBackground, appDark: Boolean): Color = when (background) {
    ComicBackground.AUTO -> if (appDark) Color.Black else Color.White
    ComicBackground.BLACK -> Color.Black
    ComicBackground.WHITE -> Color.White
    ComicBackground.GRAY -> Color(0xFF6B6B6B)
}

/** The page-turn action of the viewer on screen. */
private class TurnHolder {
    var turn: (forward: Boolean) -> Unit = {}
}

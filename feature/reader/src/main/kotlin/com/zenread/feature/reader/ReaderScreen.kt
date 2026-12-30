package com.zenread.feature.reader

import androidx.compose.material3.SnackbarDuration
import com.zenread.core.designsystem.motion.rememberLastNonNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.toColorInt
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.zenread.core.designsystem.theme.isAppAmoled
import com.zenread.core.designsystem.theme.isAppInDarkTheme
import com.zenread.core.designsystem.component.AnnotationEditorSheet
import com.zenread.core.model.ArticlePreview
import com.zenread.core.model.BookFormat
import com.zenread.core.model.FeedArticle
import com.zenread.core.model.PageTurnStyle
import com.zenread.core.model.ReaderSettings
import com.zenread.core.model.ReadingTheme
import com.zenread.core.model.TextRule
import com.zenread.feature.reader.textrules.ReaderTextRulesHost
import com.zenread.feature.reader.textrules.rememberReaderTextRules
import com.zenread.feature.textrules.TextRulesRow
import com.zenread.feature.quotecard.QuoteCardContent
import com.zenread.feature.quotecard.QuoteCardSheet
import com.zenread.feature.reader.ai.AiPanelRequest
import com.zenread.feature.reader.ai.ReaderAiHost
import com.zenread.feature.reader.aids.ReaderPageFooter
import com.zenread.feature.reader.autoread.AutoReadBar
import com.zenread.feature.reader.autoread.AutoReadEffects
import com.zenread.feature.reader.autoread.AutoReadMode
import com.zenread.feature.reader.autoread.AutoReadPhase
import com.zenread.feature.reader.autoread.AutoReadViewModel
import com.zenread.feature.reader.autoread.autoReadMode
import com.zenread.feature.reader.autoread.autoReadTouches
import com.zenread.feature.reader.comments.ReaderCommentsHost
import com.zenread.feature.reader.comments.rememberReaderComments
import com.zenread.feature.reader.aids.rememberReadingAids
import com.zenread.core.model.ReaderClock
import com.zenread.feature.reader.highlightrules.HighlightRulesRow
import com.zenread.feature.reader.highlightrules.HighlightRulesViewModel
import com.zenread.feature.reader.highlightrules.rememberHighlightRules
import com.zenread.feature.reader.highlightrules.supportsHighlightRules
import com.zenread.feature.pdftext.PdfTextHost
import com.zenread.feature.pdftext.PdfTextRow
import com.zenread.feature.reader.lookup.ReaderLookupHost
import com.zenread.feature.reader.pdf.PdfReadingViewModel
import com.zenread.feature.reader.pdf.PdfTrimRow
import com.zenread.feature.reader.lookup.rememberReaderLookupState
import com.zenread.feature.reader.image.ImageViewer
import com.zenread.feature.reader.search.ReaderSearchViewModel
import com.zenread.feature.reader.search.SearchResultBar
import com.zenread.feature.reader.search.SearchSheet
import com.zenread.feature.reader.stats.ReadingTimeLifecycle
import com.zenread.feature.reader.translate.ReaderTranslationLayer
import com.zenread.feature.reader.translate.ReaderTranslationViewModel
import com.zenread.feature.reader.tts.ReaderTtsBar
import com.zenread.feature.reader.tts.ReaderTtsViewModel
import com.zenread.feature.reader.tts.rememberReaderTts
import com.zenread.reader.engine.PageCurlFrame
import com.zenread.reader.engine.PdfReading
import com.zenread.reader.engine.PageHighlightRule
import com.zenread.reader.engine.ReaderController
import com.zenread.reader.engine.ReaderEvent
import com.zenread.reader.engine.ReaderOrigin
import com.zenread.reader.engine.ReaderStyle
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

/**
 * Opens [bookId]; [cfi] jumps to a location (e.g. a note) instead of the saved position.
 * With a [preview], [bookId] is 0 and a web article is read before it is a book (docs/feeds.md §8).
 */
@Serializable
data class ReaderKey(
    val bookId: Long,
    val cfi: String? = null,
    @Serializable(with = ArticlePreviewSerializer::class) val preview: ArticlePreview? = null,
    /** The 「订阅」 item this article was opened from: the reader offers 「上一篇 / 下一篇」. */
    val feedItemId: Long? = null,
) : NavKey

private enum class Sheet { TOC, TYPOGRAPHY, SEARCH }

@Composable
fun ReaderScreen(
    bookId: Long,
    openAt: String?,
    onBack: () -> Unit,
    /** A web article to preview instead of a book; [bookId] is then 0. */
    preview: ArticlePreview? = null,
    /**
     * The preview was saved to the library as [bookId][onPromoted]: navigation should replace this
     * entry with `ReaderKey(bookId, cfi)`. Called once any note being written is closed.
     */
    onPromoted: (bookId: Long, cfi: String?) -> Unit = { _, _ -> },
    /** The 「订阅」 item being read, for 「上一篇 / 下一篇」 (docs/feeds.md §8.1); null otherwise. */
    feedItemId: Long? = null,
    /** Another feed article was opened from here: navigation should replace this entry with it. */
    onOpenFeedArticle: (FeedArticle) -> Unit = {},
    /** Another book was opened from here (a PDF's text version): replace this entry with it. */
    onOpenBook: (bookId: Long, cfi: String?) -> Unit = { _, _ -> },
    /** 重新分章 was chosen: navigation should put it in the place of this entry, so the reader closes. */
    onRechapter: (bookId: Long) -> Unit = {},
    viewModel: ReaderViewModel = hiltViewModel<ReaderViewModel, ReaderViewModel.Factory>(
        key = "reader-$bookId-$openAt-${preview?.url}",
        creationCallback = { it.create(bookId, openAt, preview) },
    ),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // The book on screen: 0 while previewing an article, then the id it was saved as.
    val currentBookId = state.book?.id ?: bookId
    // Previews store nothing, so features tied to a book in the library are off (docs/feeds.md §8).
    val previewing = currentBookId == 0L
    // Web articles read scrolled in their own layout (docs/feeds.md §17).
    val isArticle = state.book?.isArticle == true
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    // AUTO follows the app's light/dark setting (Settings › Appearance), not just the system.
    val theme = (settings?.theme ?: ReadingTheme.AUTO).resolve(isAppInDarkTheme(), isAppAmoled())
    val pageColor = remember(theme) { Color(theme.background.toColorInt()) }
    val textColor = remember(theme) { Color(theme.text.toColorInt()) }

    ImmersiveSystemBars(showBars = state.chromeVisible, darkPage = theme.isDark)
    ReadingTimeLifecycle(viewModel.readingTime)

    val annotations by viewModel.annotations.collectAsStateWithLifecycle()
    // Tags and color names (docs/annotation-library.md).
    val annotationLibrary: ReaderAnnotationLibraryViewModel = hiltViewModel()
    val knownTags by annotationLibrary.knownTags.collectAsStateWithLifecycle()
    val colorNames by annotationLibrary.colorNames.collectAsStateWithLifecycle()
    var editTagsFirst by remember { mutableStateOf(false) }
    val translation: ReaderTranslationViewModel = hiltViewModel()
    val pageTranslation by translation.page.collectAsStateWithLifecycle()
    var controller by remember { mutableStateOf<ReaderController?>(null) }
    // Holds the WebView; in the page-curl style it draws the turn, otherwise it turns as usual.
    var pageFrame by remember { mutableStateOf<PageCurlFrame?>(null) }
    val turnPage = { direction: Int, bottom: Boolean ->
        pageFrame?.turn(direction, bottom)
            ?: if (direction > 0) controller?.nextPage() else controller?.prevPage()
    }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    var aiPanel by remember { mutableStateOf<AiPanelRequest?>(null) }
    // Spoiler-free lookup and cast list (docs/ai-lookup.md); comics have no text.
    val lookup = rememberReaderLookupState()
    val hasText = state.book?.format.let { it != null && it != BookFormat.CBZ }
    val canRechapter = rememberCanRechapter(state.book?.takeUnless { previewing || isArticle })
    var quoteCard by remember { mutableStateOf<QuoteCardContent?>(null) }
    val context = LocalContext.current
    // Read aloud (phase 3).
    val ttsViewModel: ReaderTtsViewModel = hiltViewModel()
    val tts = rememberReaderTts(state.book?.takeUnless { previewing }, controller, state.ready, viewModel.ttsChapters, ttsViewModel)
    val search: ReaderSearchViewModel = hiltViewModel()
    val searchState by search.state.collectAsStateWithLifecycle()
    // Hands-free reading (docs/auto-read.md).
    val autoRead: AutoReadViewModel = hiltViewModel()
    val autoReadState by autoRead.state.collectAsStateWithLifecycle()
    val autoReadMode = autoReadMode(state.book?.format, isArticle, settings)
    AutoReadEffects(
        viewModel = autoRead,
        controller = controller,
        ready = state.ready,
        mode = autoReadMode,
        location = state.location,
        covered = state.chromeVisible || state.selection != null || state.tapped != null || sheet != null,
        listening = tts.active,
        scrollStops = viewModel.autoScrollStops,
        onNextPage = { turnPage(1, true) },
        onStillReading = viewModel.readingTime::onInteraction,
    )
    SideEffect {
        viewModel.readingTime.autoScrolling = autoReadState.moving && autoReadMode == AutoReadMode.SCROLL
    }
    // Time / pages left, clock and focus mode (docs/reading-aids.md).
    val readingAids = rememberReadingAids(
        bookId = currentBookId,
        controller = controller,
        ready = state.ready,
        location = state.location,
        settings = settings,
        format = state.book?.format,
        listening = tts.active,
        autoReading = autoReadState.moving,
    )
    // Dialogue, names and the user's own patterns styled in the text (docs/highlight-rules.md).
    val highlightRules = rememberHighlightRules(currentBookId, state.book?.format, state.location, theme)
    var image by remember { mutableStateOf<ReaderEvent.ImageClick?>(null) }
    // AI reader comments (docs/ai-comments.md); comics have no text.
    val comments = rememberReaderComments(state.book?.takeIf { hasText && !previewing }, controller, state.ready, state.location)
    // Rules that hide or replace text on the page (docs/text-rules.md).
    val textRules = rememberReaderTextRules(state.book)
    val openSearchHit = { cfi: String? -> cfi?.let(viewModel::goTo); Unit }
    val copy = { text: String ->
        context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText(state.book?.title.orEmpty(), text))
        Unit
    }

    // Apply the view model's page commands once a page exists. The channel buffers
    // anything sent while the WebView is being (re)built.
    LaunchedEffect(controller) {
        val page = controller ?: return@LaunchedEffect
        viewModel.commands.collect { command ->
            when (command) {
                is PageCommand.ReplaceAnnotations -> page.replaceAnnotations(command.annotations)
                is PageCommand.Show -> page.showAnnotation(command.annotation)
                is PageCommand.Hide -> page.hideAnnotation(command.cfi)
                is PageCommand.GoTo -> page.goToCfi(command.cfi)
                is PageCommand.GoToHref -> page.goToHref(command.href)
                is PageCommand.GoToPercent -> page.goToPercent(command.fraction)
                PageCommand.ClearSelection -> page.clearSelection()
                PageCommand.BookmarkHere -> page.bookmarkCurrentPage()
            }
        }
    }

    // Saved to the library: hand over to the book, but not while its first note is being written.
    val currentOnPromoted by rememberUpdatedState(onPromoted)
    val savedAs = state.savedAs
    val writingNote = state.editingNoteId != null
    LaunchedEffect(savedAs, writingNote) {
        if (savedAs != null && !writingNote) currentOnPromoted(savedAs.bookId, savedAs.cfi)
    }
    val snackbar = remember { SnackbarHostState() }
    val saveFailedMessage = stringResource(R.string.reader_preview_save_failed)
    val retryLabel = stringResource(R.string.reader_preview_save_retry)
    LaunchedEffect(state.saveToLibraryFailed) {
        if (!state.saveToLibraryFailed) return@LaunchedEffect
        val result = snackbar.showSnackbar(saveFailedMessage, actionLabel = retryLabel.takeIf { state.preview != null && state.canSaveToLibrary })
        viewModel.dismissSaveError()
        if (result == SnackbarResult.ActionPerformed) viewModel.saveToLibrary()
    }

    val markDeletedMessage = stringResource(R.string.reader_mark_deleted)
    val undoLabel = stringResource(R.string.reader_undo)
    LaunchedEffect(viewModel) {
        viewModel.deletedMarks.collectLatest { marks ->
            val result = snackbar.showSnackbar(markDeletedMessage, actionLabel = undoLabel, duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) viewModel.restoreMarks(marks)
        }
    }

    // 「上一篇 / 下一篇」 within the 「订阅」 list (docs/feeds.md §8.1).
    val sequence: FeedSequenceViewModel? = feedItemId?.let { itemId ->
        hiltViewModel<FeedSequenceViewModel, FeedSequenceViewModel.Factory>(
            key = "feed-sequence-$itemId",
            creationCallback = { it.create(itemId) },
        )
    }
    val sequenceState = sequence?.state?.collectAsStateWithLifecycle()?.value ?: FeedSequenceState()
    val currentOnOpenFeedArticle by rememberUpdatedState(onOpenFeedArticle)
    val openFailedMessage = stringResource(R.string.reader_article_open_failed)
    LaunchedEffect(sequence) {
        sequence?.events?.collect { event ->
            when (event) {
                is FeedSequenceEvent.Open -> currentOnOpenFeedArticle(event.article)
                FeedSequenceEvent.Failed -> snackbar.showSnackbar(openFailedMessage)
            }
        }
    }

    BackHandler(enabled = state.selection != null || state.tapped != null) {
        if (state.tapped != null) viewModel.dismissTapped() else viewModel.clearSelection()
    }

    KeepScreenOn(
        minutes = if (autoReadState.moving) ReaderSettings.SCREEN_ON_ALWAYS else settings?.screenOnMinutes ?: ReaderSettings.SCREEN_ON_SYSTEM,
        interactions = state.interactions,
    )
    VolumeKeyPaging(
        // While listening the keys set the volume, as everywhere else; and they do not turn
        // pages behind the open contents panel.
        enabled = settings?.volumeKeyPaging == true && state.ready && !tts.active && sheet != Sheet.TOC,
        onPrevious = { turnPage(-1, true) },
        onNext = { turnPage(1, true) },
    )

    val watchTouches = if (autoReadState.phase == AutoReadPhase.OFF) Modifier else Modifier.autoReadTouches(autoRead)
    Box(Modifier.fillMaxSize().background(pageColor).then(watchTouches)) {
        val bookUrl = state.bookUrl
        val currentSettings = settings
        val activeRules = textRules.active
        if (bookUrl != null && currentSettings != null && activeRules != null) {
            ReaderWebView(
                viewModel = viewModel,
                bookUrl = bookUrl,
                settings = currentSettings,
                article = isArticle,
                theme = theme,
                onController = { controller = it },
                onPageFrame = { pageFrame = it },
                rightToLeft = state.rightToLeft,
                highlightRules = highlightRules,
                onImage = { image = it },
                onCommentsTap = comments::open,
                textRules = activeRules,
                onTextRuleProblem = textRules::onProblem,
                onTap = { x, y ->
                    if (state.tapped != null) {
                        viewModel.dismissTapped()
                        return@ReaderWebView
                    }
                    // While the page moves by itself, a tap anywhere only pauses it.
                    if (autoRead.onPageTap()) return@ReaderWebView
                    // Only comics follow the book's direction: right-to-left EPUBs (vertical
                    // Chinese and Japanese text) keep the zones their readers are used to.
                    val rightToLeft = state.rightToLeft && state.book?.format == BookFormat.CBZ
                    when (tapAction(x, state.chromeVisible, rightToLeft)) {
                        // A tap high on the page lifts the sheet's top corner.
                        TapAction.PREV -> turnPage(-1, y > 0.3f)
                        TapAction.NEXT -> turnPage(1, y > 0.3f)
                        TapAction.TOGGLE_CHROME -> viewModel.setChromeVisible(!state.chromeVisible)
                    }
                },
            )
        }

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
                onRetry = when (error) {
                    ReaderError.RENDERER_GONE -> viewModel::onReload
                    ReaderError.DOWNLOAD_FAILED -> viewModel::retryOpen
                    else -> null
                },
                onBack = onBack,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        ReaderPageFooter(
            location = state.location.takeUnless { state.chromeVisible },
            fixedLayout = state.book?.format.let { it == BookFormat.PDF || it == BookFormat.CBZ },
            color = textColor.copy(alpha = 0.6f),
            progress = { readingAids.value.footer },
            clock = settings?.clock ?: ReaderClock.OFF,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                .padding(horizontal = 24.dp, vertical = 4.dp),
        )

        // Floating bars over the page, stacked so they never overlap.
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                .padding(start = 16.dp, end = 16.dp, bottom = 28.dp),
        ) {
            SavingToLibraryChip(visible = state.savingToLibrary)
            ProgressChip(visible = sequenceState.opening, label = stringResource(R.string.reader_article_opening))
            RecapChip(
                daysAway = state.recapAfterDays,
                visible = state.ready && !state.chromeVisible,
                onRecap = {
                    viewModel.dismissRecap()
                    aiPanel = AiPanelRequest(skillId = RECAP_SKILL)
                },
                onDismiss = viewModel::dismissRecap,
            )
            ReturnChip(
                point = state.returnPoint,
                visible = !state.chromeVisible,
                onReturn = viewModel::returnToPoint,
                onDismiss = viewModel::dismissReturnPoint,
            )
            // PDF zoomed in (pinch): one tap back to the whole page.
            WholePageChip(
                visible = !state.chromeVisible && (state.location?.pdfZoom ?: 1f) > 1.01f,
                onClick = {
                    controller?.resetPdfZoom()
                    viewModel.onPdfZoomReset()
                },
            )
            SearchResultBar(
                visible = searchState.active && !state.chromeVisible && sheet != Sheet.SEARCH && sheet != Sheet.TOC,
                state = searchState,
                onPrevious = { openSearchHit(search.step(-1)) },
                onNext = { openSearchHit(search.step(1)) },
                onList = { sheet = Sheet.SEARCH },
                onClose = { search.clear(controller) },
            )
            ReaderTtsBar(
                visible = tts.active && !state.chromeVisible,
                stateFlow = ttsViewModel.state,
                onTogglePlay = ttsViewModel::togglePlayPause,
                onPrevious = ttsViewModel::previous,
                onNext = ttsViewModel::next,
                onStop = ttsViewModel::stop,
                onRate = ttsViewModel::setRate,
                onSleepTimer = ttsViewModel::setSleepTimer,
                onDismissError = ttsViewModel::clearError,
                onDismissNotice = ttsViewModel::clearNotice,
                offlineOfferFlow = ttsViewModel.offlineOffer,
                onOfflineOffer = { accept ->
                    when (accept) {
                        true -> ttsViewModel.acceptOfflineOffer()
                        false -> ttsViewModel.declineOfflineOffer()
                        null -> ttsViewModel.dismissOfflineOffer()
                    }
                },
            )
            AutoReadBar(
                visible = !state.chromeVisible,
                state = autoReadState,
                onToggle = autoRead::toggle,
                onSlower = autoRead::slower,
                onFaster = autoRead::faster,
                onStop = autoRead::stop,
                onNoticeShown = autoRead::clearNotice,
            )
        }

        rememberLastNonNull(state.selection)?.let { selection ->
            SelectionMenu(
                visible = state.selection != null,
                rect = selection.rect,
                overlapsMarks = selection.annotationIds.isNotEmpty(),
                onMark = viewModel::markSelection,
                onNote = viewModel::noteOnSelection,
                onCopy = { copy(selection.text); viewModel.clearSelection() },
                onDelete = viewModel::deleteMarksInSelection,
                onTranslate = { translation.translateSelection(selection.text); viewModel.clearSelection() },
                onReadAloud = {
                    tts.startFrom(selection.cfi)
                    viewModel.clearSelection()
                }.takeUnless { previewing },
                onAskAi = {
                    aiPanel = AiPanelRequest(quote = selection.text)
                    viewModel.clearSelection()
                }.takeUnless { previewing },
                onShareCard = {
                    quoteCard = QuoteCardContent(
                        quote = selection.text,
                        chapter = state.location?.chapterTitle,
                        bookTitle = state.book?.title.orEmpty(),
                        author = state.book?.author.orEmpty(),
                    )
                    viewModel.clearSelection()
                },
                colorNames = colorNames,
                onLookup = {
                    lookup.lookUpSelection(selection.text, selection.cfi, state.location?.chapterTitle)
                    viewModel.clearSelection()
                }.takeIf { hasText && !previewing },
                onTextRule = {
                    textRules.newRule(selection.text)
                    viewModel.clearSelection()
                }.takeIf { textRules.available },
            )
        }
        rememberLastNonNull(state.tapped)?.let { (annotation, rect) ->
            AnnotationMenu(
                visible = state.tapped != null,
                rect = rect,
                type = annotation.type,
                color = annotation.color,
                onRestyle = { type, color -> viewModel.restyle(annotation, type, color) },
                onNote = { viewModel.editNote(annotation) },
                onCopy = { copy(annotation.text); viewModel.dismissTapped() },
                onDelete = { viewModel.deleteAnnotation(annotation) },
                onShareCard = {
                    quoteCard = QuoteCardContent(
                        quote = annotation.text,
                        note = annotation.note,
                        chapter = annotation.chapter.ifBlank { state.location?.chapterTitle.orEmpty() },
                        bookTitle = state.book?.title.orEmpty(),
                        author = state.book?.author.orEmpty(),
                    )
                    viewModel.dismissTapped()
                },
                tags = annotation.tags,
                onEditTags = {
                    editTagsFirst = true
                    viewModel.editNote(annotation)
                },
                colorNames = colorNames,
            )
        }

        val chapterStarts = remember(state.toc) { TocTree.chapterStarts(state.toc) }
        ReaderChrome(
            visible = state.chromeVisible && state.ready,
            bookmarked = state.location?.bookmarkCfi != null,
            onToggleBookmark = viewModel::toggleBookmark,
            title = state.book?.title.orEmpty(),
            // An article's one chapter repeats its title; its site says more.
            chapter = if (isArticle) state.book?.siteName else state.location?.chapterTitle,
            fraction = state.location?.fraction ?: 0f,
            onBack = onBack,
            // The contents slide in over the page, not over the menu (docs/toc-drawer.md).
            onToc = {
                viewModel.setChromeVisible(false)
                sheet = Sheet.TOC
            }.takeUnless { isArticle },
            onTypography = { sheet = Sheet.TYPOGRAPHY },
            onPrevChapter = { controller?.prevSection(); Unit }.takeUnless { isArticle },
            onNextChapter = { controller?.nextSection(); Unit }.takeUnless { isArticle },
            onSeek = viewModel::goToPercent,
            chapterAt = { fraction -> TocTree.chapterAt(chapterStarts, fraction) },
            returnPoint = state.returnPoint,
            onReturn = viewModel::returnToPoint,
            // CBZ pages are pictures; there is no text to search.
            onSearch = {
                viewModel.setChromeVisible(false)
                sheet = Sheet.SEARCH
            }.takeIf { state.book?.format.let { it != null && it != BookFormat.CBZ } },
            translating = pageTranslation.active || pageTranslation.starting,
            // foliate-js translates reflowable text only; PDF and CBZ pages are images or fixed text layers.
            onToggleTranslation = translation::togglePage.takeIf {
                state.book?.format.let { it != null && it != BookFormat.PDF && it != BookFormat.CBZ }
            },
            onListen = {
                // Hiding the menu reveals the player bar.
                viewModel.setChromeVisible(false)
                if (!tts.active) tts.start()
            }.takeUnless { previewing },
            listening = tts.active,
            onAskAi = {
                viewModel.setChromeVisible(false)
                aiPanel = AiPanelRequest()
            }.takeUnless { previewing },
            progressNote = { readingAids.value.card },
            onSaveToLibrary = viewModel::saveToLibrary.takeIf { state.preview != null && state.canSaveToLibrary },
            savingToLibrary = state.savingToLibrary,
            articleNavigation = sequence?.let { seq ->
                sequenceState.neighbours?.let { neighbours ->
                    ArticleNavigation(
                        onPrevious = seq::previous.takeIf { neighbours.previous != null },
                        onNext = seq::next.takeIf { neighbours.next != null },
                        busy = sequenceState.opening,
                    )
                }
            },
            onAutoRead = {
                viewModel.setChromeVisible(false)
                if (tts.active) ttsViewModel.stop()
                autoRead.start()
            }.takeIf { autoReadMode != null },
        )

        ReaderTranslationLayer(viewModel = translation, controller = controller, theme = theme, pageReady = state.ready)

        SnackbarHost(
            snackbar,
            Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                .padding(bottom = 24.dp),
        )

        // Over everything on the page, the menu included (docs/toc-drawer.md).
        TocDrawer(
            visible = sheet == Sheet.TOC && !isArticle,
            title = state.book?.title.orEmpty(),
            items = state.toc,
            currentHref = state.location?.chapterHref,
            fraction = state.location?.fraction,
            annotations = annotations,
            onSelect = { item ->
                sheet = null
                viewModel.goToHref(item.href)
            },
            onOpenAnnotation = { annotation ->
                sheet = null
                viewModel.goTo(annotation.cfi)
            },
            onDismiss = { sheet = null },
            onRechapter = if (canRechapter) ({ onRechapter(currentBookId) }) else null,
        )
    }

    quoteCard?.let { content ->
        QuoteCardSheet(content = content, onDismiss = { quoteCard = null })
    }

    aiPanel?.takeUnless { previewing }?.let { request ->
        ReaderAiHost(
            bookId = currentBookId,
            request = request,
            controller = controller,
            chapterTitle = state.location?.chapterTitle,
            onJump = { cfi ->
                aiPanel = null
                viewModel.goTo(cfi)
            },
            onDismiss = { aiPanel = null },
            onOpenGlossary = {
                aiPanel = null
                lookup.glossaryOpen = true
            }.takeIf { hasText },
        )
    }

    ReaderCommentsHost(comments)
    ReaderTextRulesHost(textRules, snackbar)

    ReaderLookupHost(
        bookId = currentBookId,
        state = lookup,
        controller = controller,
        location = state.location,
        onJump = { cfi ->
            lookup.closeAll()
            viewModel.goTo(cfi)
        },
    )

    PdfTextHost(
        book = state.book?.takeUnless { previewing || isArticle },
        onOpen = { id, cfi ->
            sheet = null
            onOpenBook(id, cfi)
        },
    )

    when (sheet) {
        // Drawn inside the page's Box above.
        Sheet.TOC -> Unit
        Sheet.TYPOGRAPHY -> settings?.let { current ->
            TypographySheet(
                settings = current,
                article = isArticle,
                onChange = { transform -> viewModel.updateSettings(transform) },
                onDismiss = { sheet = null },
                onReadAsComic = {
                    sheet = null
                    viewModel.readAsComic()
                }.takeIf { state.book?.format == BookFormat.PDF },
                pdf = state.book?.takeUnless { previewing || isArticle }?.let { book ->
                    {
                        if (book.format == BookFormat.PDF) PdfTrimRow(book.fileHash, controller)
                        PdfTextRow(book, state.location?.cfi)
                    }
                },
                highlightRules = if (supportsHighlightRules(state.book?.format)) {
                    { HighlightRulesRow(controller, theme, preview = previewing) }
                } else {
                    null
                },
                extra = { if (textRules.available) TextRulesRow(textRules.book) },
            )
        }
        Sheet.SEARCH -> SearchSheet(
            state = searchState,
            onQueryChange = search::setQuery,
            onSearch = { controller?.let(search::search) },
            onOpen = { index ->
                sheet = null
                openSearchHit(search.select(index))
            },
            onDismiss = { sheet = null },
        )
        null -> Unit
    }

    image?.let { click ->
        ImageViewer(click = click, controller = controller, onDismiss = { image = null })
    }

    state.editingNoteId?.let { id ->
        annotations.firstOrNull { it.id == id }?.let { annotation ->
            AnnotationEditorSheet(
                quote = annotation.text,
                initialNote = annotation.note.orEmpty(),
                initialTags = annotation.tags,
                knownTags = knownTags,
                accent = hexColor(annotation.color),
                onSave = { note, tags ->
                    editTagsFirst = false
                    viewModel.saveNoteAndTags(id, note, tags)
                },
                onDismiss = {
                    editTagsFirst = false
                    viewModel.dismissNoteEditor()
                },
                focusTags = editTagsFirst,
            )
        }
    }
}

@Composable
private fun ReaderWebView(
    viewModel: ReaderViewModel,
    bookUrl: String,
    settings: ReaderSettings,
    article: Boolean,
    theme: ReadingTheme,
    onController: (ReaderController?) -> Unit,
    onImage: (ReaderEvent.ImageClick) -> Unit,
    onCommentsTap: (String) -> Unit,
    onTap: (x: Float, y: Float) -> Unit,
    onPageFrame: (PageCurlFrame?) -> Unit,
    /** The book's pages turn right to left: the curl lifts the left edge. */
    rightToLeft: Boolean,
    highlightRules: List<PageHighlightRule>,
    textRules: List<TextRule>,
    onTextRuleProblem: (ReaderEvent.TextRuleProblem) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val locale = LocalLocale.current.toLanguageTag()
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnImage by rememberUpdatedState(onImage)
    val currentOnCommentsTap by rememberUpdatedState(onCommentsTap)
    val currentOnTextRuleProblem by rememberUpdatedState(onTextRuleProblem)
    // Only the two fields this view needs, so a page turn does not recompose it.
    val initialState = remember(viewModel) { viewModel.state.value.let { WebViewState(it.ready, it.error) } }
    val state by remember(viewModel) {
        viewModel.state.map { WebViewState(it.ready, it.error) }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialState)
    val translation: ReaderTranslationViewModel = hiltViewModel()
    val search: ReaderSearchViewModel = hiltViewModel()
    val highlightRulesViewModel: HighlightRulesViewModel = hiltViewModel()
    val pdfReading: PdfReadingViewModel = hiltViewModel()

    // Space for status/navigation bars, in CSS px (= dp in WebView), constant whether or
    // not the bars are showing, so toggling the menu never re-paginates.
    val topInset = with(density) { WindowInsets.statusBarsIgnoringVisibility.getTop(this).toDp().value.roundToInt() }
    val bottomInset = with(density) {
        WindowInsets.navigationBarsIgnoringVisibility.getBottom(this).toDp().value.roundToInt() + FOOTER_HEIGHT_DP
    }
    val styleFor = { s: ReaderSettings, t: ReadingTheme ->
        ReaderStyle.build(s, t, locale, topInset, bottomInset, article, highlightRules, textRules)
    }

    // Bumping this rebuilds the WebView, e.g. after the renderer process died.
    var generation by remember { mutableIntStateOf(0) }
    val (page, frame) = remember(bookUrl, generation) {
        // A page prepared ahead of time skips creating the WebView and loading the scripts.
        // After a renderer crash, start from a fresh one.
        val page = viewModel.webViewPool.acquire(context, fresh = generation != 0)
        val frame = PageCurlFrame(context, page.webView)
        page.connect(onRendererGone = viewModel::onRendererGone) { name, args ->
            // PDFs ask once on opening; the answer turns on pinch zoom, panning and trimmed margins.
            if (name == PdfReading.SETTINGS_CALL) {
                return@connect PdfReading.settings(pdfReading.trimMarginsNow(viewModel.state.value.book?.fileHash))
            }
            val event = ReaderEvent.parse(name, args)
            when (event) {
                null -> Unit
                is ReaderEvent.Tap -> currentOnTap(event.x, event.y)
                is ReaderEvent.PageTurnRequest -> frame.turn(event.direction)
                is ReaderEvent.Relocated -> {
                    frame.columns = event.columns
                    viewModel.onEvent(event)
                }
                is ReaderEvent.TranslateRequest -> return@connect translation.answer(event)
                is ReaderEvent.SearchHits, is ReaderEvent.SearchProgress, is ReaderEvent.SearchFailed ->
                    search.onEvent(event)
                is ReaderEvent.ImageClick -> {
                    viewModel.onEvent(event)
                    currentOnImage(event)
                }
                is ReaderEvent.CommentsTap -> {
                    viewModel.onEvent(event)
                    currentOnCommentsTap(event.cfi)
                }
                is ReaderEvent.HighlightRulesStatus -> highlightRulesViewModel.onStatus(event.status)
                is ReaderEvent.TextRuleProblem -> currentOnTextRuleProblem(event)
                else -> viewModel.onEvent(event)
            }
            null
        }
        page.open(
            ReaderOrigin.readerUrl(
                bookUrl = bookUrl,
                initialCfi = viewModel.state.value.initialLocation,
                style = styleFor(settings, theme),
                importing = false,
            ),
        )
        page to frame
    }
    val webView = page.webView
    DisposableEffect(page) {
        val controller = ReaderController(webView)
        onController(controller)
        frame.turner = controller::turnPageUnderCurl
        frame.instantTurn = { direction -> if (direction > 0) controller.nextPage() else controller.prevPage() }
        // Read when a turn starts, so always the current state.
        frame.canCurl = {
            val now = viewModel.state.value
            now.ready && !now.chromeVisible && now.selection == null && now.tapped == null &&
                (now.location?.pdfZoom ?: 1f) <= 1.01f
        }
        onPageFrame(frame)
        onDispose {
            onPageFrame(null)
            onController(null)
            page.destroy()
            // Prepare the next book's page once the exit transition is over.
            viewModel.webViewPool.prewarmWhenIdle()
        }
    }

    // A crash shows an error with retry; retry clears the error, which rebuilds the view.
    var lastError by remember { mutableStateOf(state.error) }
    LaunchedEffect(state.error) {
        if (lastError == ReaderError.RENDERER_GONE && state.error == null) generation++
        lastError = state.error
    }

    // Live style updates after the first load. Each one lays the chapter out again, and dragging a
    // slider sends one per step, so a settings change waits for the next; a theme is drawn at once.
    val styledTheme = remember(webView) { arrayOfNulls<ReadingTheme>(1) }
    LaunchedEffect(webView, settings, theme, state.ready, highlightRules, textRules) {
        if (!state.ready) return@LaunchedEffect
        if (styledTheme[0] == theme) delay(STYLE_SETTLE_MS)
        styledTheme[0] = theme
        ReaderController(webView).changeStyle(styleFor(settings, theme))
    }
    SideEffect {
        frame.curlEnabled = settings.pageTurn == PageTurnStyle.CURL && !article
        frame.paperColor = theme.background.toColorInt()
        frame.rightToLeft = rightToLeft
        frame.durationScale = settings.pageTurnSpeed.durationScale
        // The page's bottom margin leaves this strip blank; the footer drawn over it stays put.
        frame.footerHeight = (bottomInset * density.density).roundToInt()
    }

    // The page fades in once foliate-js has laid it out, instead of popping in after the spinner.
    val pageAlpha by animateFloatAsState(
        targetValue = if (state.ready) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.slowEffectsSpec(),
        label = "page-alpha",
    )
    if (state.error != ReaderError.RENDERER_GONE) {
        AndroidView(factory = { frame }, modifier = Modifier.fillMaxSize().graphicsLayer { alpha = pageAlpha })
    }
}

/** The part of the reader state [ReaderWebView] reacts to. */
private data class WebViewState(val ready: Boolean, val error: ReaderError?)

private const val FOOTER_HEIGHT_DP = 20

/** How long the reading settings must hold still before the page is laid out with them. */
private const val STYLE_SETTLE_MS = 100L

/** [com.zenread.data.ai.skills.ReadingSkills] id of the recap skill. */
private const val RECAP_SKILL = "recap"

package com.zenread.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.core.model.FeedArticle
import com.zenread.feature.reader.ReaderKey
import com.zenread.feature.library.detail.BookDetailKey
import com.zenread.feature.library.detail.BookDetailScreen
import com.zenread.feature.library.rechapter.RechapterKey
import com.zenread.feature.library.rechapter.RechapterScreen
import com.zenread.feature.reader.ReaderRoute
import com.zenread.feature.settings.PlaceholderSettingsScreen
import com.zenread.feature.settings.SettingsCategory
import com.zenread.feature.settings.SettingsCategoryKey
import com.zenread.feature.settings.ai.AiSettingsScreen
import com.zenread.feature.settings.reading.ReadingSettingsScreen
import com.zenread.feature.settings.sync.SyncSettingsScreen
import com.zenread.feature.settings.sync.WebPairingKey
import com.zenread.feature.settings.sync.WebPairingScreen
import com.zenread.feature.settings.translate.TranslateSettingsScreen
import com.zenread.feature.settings.tts.TtsSettingsScreen
import com.zenread.feature.settings.update.AutoUpdateCheck
import com.zenread.feature.settings.appearance.AppearanceSettingsScreen
import com.zenread.feature.settings.about.AboutLicensesKey
import com.zenread.feature.settings.about.AboutLicensesScreen
import com.zenread.feature.settings.about.AboutScreen
import com.zenread.feature.stats.YearReportKey
import com.zenread.feature.stats.YearReportScreen
import com.zenread.feature.library.transfer.WifiTransferKey
import com.zenread.feature.library.transfer.WifiTransferScreen
import com.zenread.feature.widget.WidgetLink
import com.zenread.feature.highlightchat.HighlightChatKey
import com.zenread.feature.highlightchat.HighlightChatScreen
import com.zenread.feature.review.DailyReviewKey
import com.zenread.feature.review.DailyReviewScreen
import com.zenread.feature.review.ReviewSettingsScreen
import com.zenread.feature.feeds.AddFeedKey
import com.zenread.feature.feeds.FeedDetailKey
import com.zenread.feature.feeds.FeedManageKey
import com.zenread.feature.feeds.add.AddFeedScreen
import com.zenread.feature.feeds.manage.FeedDetailScreen
import com.zenread.feature.feeds.manage.FeedManageScreen
import com.zenread.feature.feeds.settings.FeedSettingsScreen
import com.zenread.core.model.HideableTab
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.Serializable

/** The tabbed home (library, notes, settings); always the bottom of the back stack. */
@Serializable
data object HomeKey : NavKey

/**
 * Root shell. The back stack is Home plus any full-screen pages pushed on top of it (reader,
 * settings pages). The navigation bar belongs to Home, so it slides away together with Home
 * instead of vanishing mid-transition, and the reader never resizes while it opens.
 */
@Composable
fun ZenReadApp(
    widgetLinks: Flow<WidgetLink> = emptyFlow(),
    /** Navigation bar tabs turned off in Settings › Appearance. */
    hiddenTabs: Set<HideableTab> = emptySet(),
) {
    val backStack = rememberNavBackStack(HomeKey)
    val back = { backStack.removeLastOrNull(); Unit }
    var tab by rememberSaveable { mutableStateOf(HomeTab.LIBRARY) }

    // The open tab was just turned off: back to the library. Only when the choice changes, so a
    // widget can still open a hidden tab (statistics) for a look.
    LaunchedEffect(hiddenTabs) {
        if (!tab.shownWith(hiddenTabs)) tab = HomeTab.LIBRARY
    }

    // Home-screen widget taps (feature:widget): back to Home, then the book or the tab.
    LaunchedEffect(widgetLinks) {
        widgetLinks.collect { link ->
            val top = backStack.lastOrNull()
            if (link is WidgetLink.Book && link.cfi == null && top is ReaderKey && top.bookId == link.bookId) {
                return@collect // already reading it
            }
            while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
            when (link) {
                is WidgetLink.Book -> {
                    tab = HomeTab.LIBRARY
                    backStack.add(ReaderKey(link.bookId, link.cfi))
                }
                WidgetLink.Stats -> tab = HomeTab.STATS
                WidgetLink.Library -> tab = HomeTab.LIBRARY
            }
        }
    }

    // Back on another tab returns to the library before leaving the app, but only while Home
    // is the whole back stack. Activity BackHandlers and NavDisplay's own handler are ordered
    // by when they were enabled, so a handler that stayed enabled under a pushed page could
    // swallow that page's back gesture (seen on Android 17).
    BackHandler(enabled = backStack.size == 1 && tab != HomeTab.LIBRARY) { tab = HomeTab.LIBRARY }
    val motion = MaterialTheme.motionScheme
    val slide = with(LocalDensity.current) { SLIDE_DISTANCE.roundToPx() }

    // Once a day, the first time the app starts: offer a newer release if there is one.
    AutoUpdateCheck()

    NavDisplay(
        backStack = backStack,
        onBack = back,
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        transitionSpec = { ZenMotion.forward(motion, slide) },
        popTransitionSpec = { ZenMotion.back(motion, slide) },
        predictivePopTransitionSpec = { ZenMotion.predictiveBack(motion, slide) },
        entryProvider = releasePoppedEntries(backStack, entryProvider {
            entry<HomeKey> {
                HomeScreen(
                    tab = tab,
                    onSelectTab = { tab = it },
                    hiddenTabs = hiddenTabs,
                    onOpenBook = { bookId, cfi -> backStack.add(ReaderKey(bookId, cfi)) },
                    onOpenBookDetails = { backStack.add(BookDetailKey(it)) },
                    onOpenSettings = { backStack.add(SettingsCategoryKey(it)) },
                    onOpenYearReport = { backStack.add(YearReportKey) },
                    onOpenWifiTransfer = { backStack.add(WifiTransferKey) },
                    onOpenHighlightChat = { backStack.add(HighlightChatKey) },
                    onOpenDailyReview = { backStack.add(DailyReviewKey()) },
                    onOpenArticlePreview = { backStack.add(ReaderKey(0, preview = it, feedItemId = it.feedItemId)) },
                    onOpenFeedItemBook = { bookId, itemId -> backStack.add(ReaderKey(bookId, feedItemId = itemId)) },
                    onAddFeed = { backStack.add(AddFeedKey) },
                    onManageFeeds = { backStack.add(FeedManageKey(failingOnly = it)) },
                )
            }
            entry<ReaderKey> { key ->
                // CBZ opens in the native comic reader, everything else in the WebView reader.
                ReaderRoute(
                    bookId = key.bookId,
                    openAt = key.cfi,
                    onBack = back,
                    // A previewed web article (docs/feeds.md §8); once saved it becomes that book.
                    preview = key.preview,
                    onPromoted = { id, cfi -> backStack[backStack.lastIndex] = ReaderKey(id, cfi, feedItemId = key.feedItemId) },
                    // 「上一篇 / 下一篇」 replace the article, so back still returns to the 「订阅」 list.
                    feedItemId = key.feedItemId,
                    onOpenFeedArticle = { article -> backStack[backStack.lastIndex] = readerKeyFor(article) },
                    // Between a PDF and its text version (docs/pdf-reflow.md §5).
                    onOpenBook = { id, cfi -> backStack[backStack.lastIndex] = ReaderKey(id, cfi) },
                    // The reader has to let go of the book first; it opens again afterwards.
                    onRechapter = { id -> backStack[backStack.lastIndex] = RechapterKey(id, fromReader = true) },
                )
            }
            entry<SettingsCategoryKey> { key ->
                // Each phase adds its category here.
                when (key.category) {
                    SettingsCategory.TRANSLATE -> TranslateSettingsScreen(onBack = back)
                    SettingsCategory.TTS -> TtsSettingsScreen(onBack = back)
                    SettingsCategory.AI -> AiSettingsScreen(onBack = back)
                    SettingsCategory.SYNC -> SyncSettingsScreen(onBack = back, onOpenWebPairing = { backStack.add(WebPairingKey) })
                    SettingsCategory.READING -> ReadingSettingsScreen(onBack = back)
                    SettingsCategory.APPEARANCE -> AppearanceSettingsScreen(onBack = back)
                    SettingsCategory.ABOUT -> AboutScreen(
                        onBack = back,
                        onOpenLicenses = { backStack.add(AboutLicensesKey()) },
                        onOpenLicenseText = { backStack.add(AboutLicensesKey(it)) },
                    )
                    SettingsCategory.REVIEW -> ReviewSettingsScreen(onBack = back)
                    SettingsCategory.FEEDS -> FeedSettingsScreen(onBack = back)
                    else -> PlaceholderSettingsScreen(key.category, onBack = back)
                }
            }
            entry<BookDetailKey> { key ->
                BookDetailScreen(
                    bookId = key.bookId,
                    onBack = back,
                    onRead = { backStack.add(ReaderKey(it)) },
                    onOpenBookAt = { id, cfi -> backStack.add(ReaderKey(id, cfi)) },
                    onRechapter = { backStack.add(RechapterKey(it)) },
                )
            }
            entry<RechapterKey> { key ->
                val leave = {
                    if (key.fromReader) backStack[backStack.lastIndex] = ReaderKey(key.bookId) else back()
                }
                // The system's Back would skip the reader this page took the place of.
                BackHandler(enabled = key.fromReader, onBack = leave)
                RechapterScreen(bookId = key.bookId, onBack = leave, onDone = leave)
            }
            entry<AboutLicensesKey> { key ->
                AboutLicensesScreen(
                    componentId = key.componentId,
                    onBack = back,
                    onOpenComponent = { backStack.add(AboutLicensesKey(it)) },
                )
            }
            entry<WebPairingKey> {
                WebPairingScreen(onBack = back)
            }
            entry<YearReportKey> {
                YearReportScreen(onBack = back, onOpenBook = { backStack.add(ReaderKey(it, null)) })
            }
            entry<WifiTransferKey> {
                WifiTransferScreen(onBack = back)
            }
            entry<HighlightChatKey> {
                HighlightChatScreen(
                    onBack = back,
                    onOpen = { bookId, cfi -> backStack.add(ReaderKey(bookId, cfi)) },
                    onOpenAiSettings = { backStack.add(SettingsCategoryKey(SettingsCategory.AI)) },
                )
            }
            entry<DailyReviewKey> { key ->
                DailyReviewScreen(
                    key = key,
                    onBack = back,
                    onOpenBook = { bookId, cfi -> backStack.add(ReaderKey(bookId, cfi)) },
                    onOpenTheme = { backStack.add(it) },
                    onOpenSettings = { backStack.add(SettingsCategoryKey(SettingsCategory.REVIEW)) },
                )
            }
            // Subscriptions (feature:feeds, docs/feeds.md §9).
            entry<FeedManageKey> { key ->
                FeedManageScreen(
                    failingOnly = key.failingOnly,
                    onBack = back,
                    onOpenFeed = { backStack.add(FeedDetailKey(it)) },
                    onAddFeed = { backStack.add(AddFeedKey) },
                )
            }
            entry<FeedDetailKey> { key ->
                FeedDetailScreen(feedId = key.feedId, onBack = back)
            }
            entry<AddFeedKey> {
                AddFeedScreen(
                    onBack = back,
                    onDone = { back() },
                    onOpenSettings = { backStack.add(SettingsCategoryKey(SettingsCategory.FEEDS)) },
                )
            }
        }),
    )
}

/** Material shared-axis distance. */
private val SLIDE_DISTANCE = 30.dp

/** The reader entry for a feed article opened from the reader (docs/feeds.md §8.1). */
private fun readerKeyFor(article: FeedArticle): ReaderKey = when (article) {
    is FeedArticle.Book -> ReaderKey(article.bookId, feedItemId = article.feedItemId)
    is FeedArticle.Preview -> ReaderKey(0, preview = article.preview, feedItemId = article.feedItemId)
}

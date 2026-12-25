package com.zenread.app.ui

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.RssFeed
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.zenread.app.R
import com.zenread.core.designsystem.component.LocalFloatingBottomInset
import com.zenread.core.designsystem.component.LocalTabReselected
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.core.model.HideableTab
import com.zenread.core.model.ArticlePreview
import com.zenread.feature.feeds.list.FeedsScreen
import com.zenread.feature.feeds.list.FeedsTabIcon
import com.zenread.feature.feeds.list.feedsTabNewArticlesDescription
import com.zenread.feature.feeds.list.rememberFeedsTabHasNew
import com.zenread.feature.library.LibraryScreen
import com.zenread.feature.notes.NotesScreen
import com.zenread.feature.reader.tts.ListeningBar
import com.zenread.feature.review.DailyReviewEntryCard
import com.zenread.feature.settings.SettingsCategory
import com.zenread.feature.settings.SettingsScreen
import com.zenread.feature.settings.sync.SyncOnEnterEffect
import com.zenread.feature.settings.sync.SyncStatusDot
import com.zenread.feature.stats.StatsScreen
import kotlinx.coroutines.flow.MutableSharedFlow

internal enum class HomeTab(
    @param:StringRes val label: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    /** Its switch in Settings › Appearance; null for tabs that are always shown. */
    val hideable: HideableTab? = null,
) {
    LIBRARY(R.string.nav_library, Icons.Rounded.AutoStories, Icons.Outlined.AutoStories),
    FEEDS(R.string.nav_feeds, Icons.Rounded.RssFeed, Icons.Outlined.RssFeed, HideableTab.FEEDS),
    NOTES(R.string.nav_notes, Icons.Rounded.EditNote, Icons.Outlined.EditNote, HideableTab.NOTES),
    STATS(R.string.nav_stats, Icons.Rounded.Insights, Icons.Outlined.Insights, HideableTab.STATS),
    SETTINGS(R.string.nav_settings, Icons.Rounded.Settings, Icons.Outlined.Settings),
    ;

    fun shownWith(hidden: Set<HideableTab>): Boolean = hideable == null || hideable !in hidden
}

/**
 * Library, feeds, notes, statistics and settings behind a navigation bar (rail on wide windows). Tabs switch
 * with a fade through and keep their scroll position. [tab] is owned by the root so its
 * Back rule can depend on what is on top of the back stack (see `ZenReadApp`).
 */
@Composable
internal fun HomeScreen(
    tab: HomeTab,
    onSelectTab: (HomeTab) -> Unit,
    /** Tabs turned off in Settings › Appearance. A hidden [tab] still shows (a widget can open it). */
    hiddenTabs: Set<HideableTab>,
    onOpenBook: (bookId: Long, cfi: String?) -> Unit,
    onOpenBookDetails: (bookId: Long) -> Unit,
    onOpenSettings: (SettingsCategory) -> Unit,
    onOpenYearReport: () -> Unit = {},
    onOpenWifiTransfer: () -> Unit = {},
    onOpenHighlightChat: () -> Unit = {},
    onOpenDailyReview: () -> Unit = {},
    onOpenArticlePreview: (ArticlePreview) -> Unit = {},
    /** A saved feed item's book, opened from the 「订阅」 list (with 「上一篇 / 下一篇」). */
    onOpenFeedItemBook: (bookId: Long, feedItemId: Long) -> Unit = { bookId, _ -> onOpenBook(bookId, null) },
    onAddFeed: () -> Unit = {},
    onManageFeeds: (failingOnly: Boolean) -> Unit = {},
) {
    val tabStates = rememberSaveableStateHolder()
    val motion = MaterialTheme.motionScheme
    val density = LocalDensity.current

    // The read-aloud mini player floats over the tabs: above the library's add button, close
    // to the navigation bar elsewhere. Lists get its space as extra bottom padding, so their
    // last items can scroll out from under it instead of handing their taps to it.
    var barHeight by remember { mutableStateOf(0.dp) }
    val barTarget = if (tab == HomeTab.LIBRARY) BAR_OFFSET_ABOVE_FAB else BAR_OFFSET
    // Only read while placing the bar: read here, every frame of the slide would recompose the
    // whole home screen, and the lists would get new padding just while the tabs switch.
    val barOffset = animateDpAsState(
        targetValue = barTarget,
        animationSpec = motion.defaultSpatialSpec(),
        label = "listening-bar-offset",
    )
    val floatingInset = if (barHeight > 0.dp) barTarget + barHeight + BAR_GAP else 0.dp

    // Sync each time home comes into view: app opened or brought back, a book closed.
    SyncOnEnterEffect()

    // A dot on 「订阅」 for new articles while another tab is open (docs/feeds.md §9).
    val feedsDot = rememberFeedsTabHasNew() && tab != HomeTab.FEEDS
    val feedsDotDescription = feedsTabNewArticlesDescription()

    // Tapping the open tab again takes its list back to the top.
    val reselected = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }

    NavigationSuiteScaffold(
        layoutType = NavigationSuiteScaffoldDefaults.calculateFromAdaptiveInfo(currentWindowAdaptiveInfoV2()),
        navigationSuiteItems = {
            HomeTab.entries.filter { it.shownWith(hiddenTabs) }.forEach { destination ->
                val selected = destination == tab
                item(
                    selected = selected,
                    onClick = { if (selected) reselected.tryEmit(Unit) else onSelectTab(destination) },
                    icon = {
                        val icon = @Composable {
                            Crossfade(selected, animationSpec = motion.defaultEffectsSpec(), label = "tab-icon") { on ->
                                Icon(if (on) destination.selectedIcon else destination.unselectedIcon, contentDescription = null)
                            }
                        }
                        if (destination == HomeTab.FEEDS) FeedsTabIcon(feedsDot, icon) else icon()
                    },
                    modifier = if (destination == HomeTab.FEEDS && feedsDot) {
                        Modifier.semantics { stateDescription = feedsDotDescription }
                    } else {
                        Modifier
                    },
                    label = { Text(stringResource(destination.label)) },
                )
            }
        },
    ) {
        Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalFloatingBottomInset provides floatingInset, LocalTabReselected provides reselected) {
        AnimatedContent(
            targetState = tab,
            transitionSpec = { ZenMotion.fadeThrough(motion) },
            label = "home-tab",
        ) { current ->
            tabStates.SaveableStateProvider(current.name) {
                when (current) {
                    HomeTab.LIBRARY -> LibraryScreen(
                        onOpenBook = { onOpenBook(it, null) },
                        onOpenDetails = onOpenBookDetails,
                        onOpenWifiTransfer = onOpenWifiTransfer,
                        titleAccessory = {
                            SyncStatusDot(onOpenSyncSettings = { onOpenSettings(SettingsCategory.SYNC) })
                        },
                    )
                    // Subscriptions (feature:feeds, docs/feeds.md §9).
                    HomeTab.FEEDS -> FeedsScreen(
                        onOpenBook = { onOpenBook(it, null) },
                        onOpenPreview = onOpenArticlePreview,
                        onOpenItemBook = onOpenFeedItemBook,
                        onAddFeed = onAddFeed,
                        onManageFeeds = onManageFeeds,
                        onOpenSettings = { onOpenSettings(SettingsCategory.FEEDS) },
                    )
                    HomeTab.NOTES -> NotesScreen(
                        onOpen = { bookId, cfi -> onOpenBook(bookId, cfi) },
                        onOpenHighlightChat = onOpenHighlightChat,
                        // Daily review entry (feature:review, docs/daily-review.md).
                        header = { DailyReviewEntryCard(onOpen = onOpenDailyReview) },
                    )
                    HomeTab.STATS -> StatsScreen(onOpenBook = { onOpenBook(it, null) }, onOpenYearReport = onOpenYearReport)
                    HomeTab.SETTINGS -> SettingsScreen(onOpenCategory = onOpenSettings)
                }
            }
        }
        }
        // Read-aloud that continues after the reader closed (ARCHITECTURE.md §17).
        ListeningBar(
            onOpenBook = { onOpenBook(it, null) },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp)
                .offset { IntOffset(0, -barOffset.value.roundToPx()) }
                // Zero once the bar has animated away (nothing is composed then).
                .onSizeChanged { barHeight = with(density) { it.height.toDp() } },
        )
        }
    }
}

/** Mini player position above the bottom of the tab content: clears the library's add button. */
private val BAR_OFFSET_ABOVE_FAB = 96.dp
private val BAR_OFFSET = 16.dp

/** Space between the mini player and a list's last item scrolled fully up. */
private val BAR_GAP = 8.dp

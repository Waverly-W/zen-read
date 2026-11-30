package com.zenread.app.ui

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.zenread.app.R
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.feature.library.LibraryScreen
import com.zenread.feature.notes.NotesScreen
import com.zenread.feature.reader.tts.ListeningBar
import com.zenread.feature.settings.SettingsCategory
import com.zenread.feature.settings.SettingsScreen
import com.zenread.feature.stats.StatsScreen

internal enum class HomeTab(
    @param:StringRes val label: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    LIBRARY(R.string.nav_library, Icons.Rounded.AutoStories, Icons.Outlined.AutoStories),
    NOTES(R.string.nav_notes, Icons.Rounded.EditNote, Icons.Outlined.EditNote),
    STATS(R.string.nav_stats, Icons.Rounded.Insights, Icons.Outlined.Insights),
    SETTINGS(R.string.nav_settings, Icons.Rounded.Settings, Icons.Outlined.Settings),
}

/**
 * Library, notes, statistics and settings behind a navigation bar (rail on wide windows). Tabs switch
 * with a fade through and keep their scroll position. [tab] is owned by the root so its
 * Back rule can depend on what is on top of the back stack (see `ZenReadApp`).
 */
@Composable
internal fun HomeScreen(
    tab: HomeTab,
    onSelectTab: (HomeTab) -> Unit,
    onOpenBook: (bookId: Long, cfi: String?) -> Unit,
    onOpenBookDetails: (bookId: Long) -> Unit,
    onOpenSettings: (SettingsCategory) -> Unit,
    onOpenYearReport: () -> Unit = {},
    onOpenWifiTransfer: () -> Unit = {},
) {
    val tabStates = rememberSaveableStateHolder()
    val motion = MaterialTheme.motionScheme

    NavigationSuiteScaffold(
        layoutType = NavigationSuiteScaffoldDefaults.calculateFromAdaptiveInfo(currentWindowAdaptiveInfoV2()),
        navigationSuiteItems = {
            HomeTab.entries.forEach { destination ->
                val selected = destination == tab
                item(
                    selected = selected,
                    onClick = { onSelectTab(destination) },
                    icon = {
                        Icon(
                            if (selected) destination.selectedIcon else destination.unselectedIcon,
                            contentDescription = null,
                        )
                    },
                    label = { Text(stringResource(destination.label)) },
                )
            }
        },
    ) {
        Box(Modifier.fillMaxSize()) {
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
                    )
                    HomeTab.NOTES -> NotesScreen(onOpen = { bookId, cfi -> onOpenBook(bookId, cfi) })
                    HomeTab.STATS -> StatsScreen(onOpenBook = { onOpenBook(it, null) }, onOpenYearReport = onOpenYearReport)
                    HomeTab.SETTINGS -> SettingsScreen(onOpenCategory = onOpenSettings)
                }
            }
        }
        // Read-aloud that continues after the reader closed (ARCHITECTURE.md §17).
        ListeningBar(
            onOpenBook = { onOpenBook(it, null) },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(start = 16.dp, end = 16.dp, bottom = 96.dp),
        )
        }
    }
}

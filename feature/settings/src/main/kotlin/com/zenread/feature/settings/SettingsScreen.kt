package com.zenread.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import com.zenread.core.designsystem.component.OnTabReselected
import com.zenread.core.designsystem.component.floatingBottomPadding
import com.zenread.core.designsystem.component.returnToTop
import kotlinx.serialization.Serializable

/** Top-level settings pages. Each phase routes its category to its own screen in the app module. */
enum class SettingsCategory { APPEARANCE, READING, SYNC, AI, TTS, TRANSLATE, ABOUT, REVIEW, FEEDS }

/** Detail page for one settings category. */
@Serializable
data class SettingsCategoryKey(val category: SettingsCategory) : NavKey

private data class SettingsEntry(
    val category: SettingsCategory,
    val icon: ImageVector,
    @param:StringRes val title: Int,
    @param:StringRes val summary: Int,
)

private val entries = listOf(
    SettingsEntry(SettingsCategory.APPEARANCE, Icons.Rounded.Palette, R.string.settings_appearance, R.string.settings_appearance_summary),
    SettingsEntry(SettingsCategory.READING, Icons.AutoMirrored.Rounded.MenuBook, R.string.settings_reading, R.string.settings_reading_summary),
    SettingsEntry(SettingsCategory.SYNC, Icons.Rounded.CloudSync, R.string.settings_sync, R.string.settings_sync_summary),
    SettingsEntry(SettingsCategory.AI, Icons.Rounded.AutoAwesome, R.string.settings_ai, R.string.settings_ai_summary),
    SettingsEntry(SettingsCategory.TTS, Icons.Rounded.Headphones, R.string.settings_tts, R.string.settings_tts_summary),
    SettingsEntry(SettingsCategory.TRANSLATE, Icons.Rounded.Translate, R.string.settings_translate, R.string.settings_translate_summary),
    // Daily review (feature:review): its page is ReviewSettingsScreen, wired in ZenReadApp.
    SettingsEntry(SettingsCategory.REVIEW, Icons.Rounded.FormatQuote, R.string.settings_review, R.string.settings_review_summary),
    // Feeds (feature:feeds, docs/feeds.md): its page is FeedSettingsScreen, wired in ZenReadApp.
    SettingsEntry(SettingsCategory.FEEDS, Icons.Rounded.RssFeed, R.string.settings_feeds, R.string.settings_feeds_summary),
    SettingsEntry(SettingsCategory.ABOUT, Icons.Rounded.Info, R.string.settings_about, R.string.settings_about_summary),
)

@Composable
fun SettingsScreen(
    onOpenCategory: (SettingsCategory) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val listState = rememberLazyListState()
    OnTabReselected { listState.returnToTop(scrollBehavior) }
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + floatingBottomPadding(own = 16.dp),
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(entries) { index, entry ->
                SegmentedRow(
                    entry = entry,
                    shape = segmentShape(index, entries.size),
                    onClick = { onOpenCategory(entry.category) },
                )
            }
        }
    }
}

/** Expressive grouped-list shape: large outer corners, small inner corners. */
private fun segmentShape(index: Int, count: Int): RoundedCornerShape {
    val outer = 24.dp
    val inner = 4.dp
    return RoundedCornerShape(
        topStart = if (index == 0) outer else inner,
        topEnd = if (index == 0) outer else inner,
        bottomStart = if (index == count - 1) outer else inner,
        bottomEnd = if (index == count - 1) outer else inner,
    )
}

@Composable
private fun SegmentedRow(
    entry: SettingsEntry,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        ListItem(
            supportingContent = { Text(stringResource(entry.summary)) },
            leadingContent = { Icon(entry.icon, contentDescription = null) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Text(stringResource(entry.title))
        }
    }
}

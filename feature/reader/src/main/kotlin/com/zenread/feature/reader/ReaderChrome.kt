package com.zenread.feature.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SlowMotionVideo
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zenread.core.designsystem.component.SwapContent
import com.zenread.core.designsystem.component.ZenSlider
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.core.designsystem.motion.rememberLastNonNull
import kotlin.math.roundToInt

@Composable
internal fun ReaderChrome(
    visible: Boolean,
    bookmarked: Boolean,
    onToggleBookmark: () -> Unit,
    title: String,
    chapter: String?,
    fraction: Float,
    onBack: () -> Unit,
    /** Contents and chapter skipping; hidden when null (web articles are one scrolled page). */
    onToc: (() -> Unit)?,
    onTypography: () -> Unit,
    onPrevChapter: (() -> Unit)?,
    onNextChapter: (() -> Unit)?,
    onSeek: (Float) -> Unit,
    /** Name of the chapter at a position, shown while the progress slider is dragged there. */
    chapterAt: (Float) -> String? = { null },
    translating: Boolean = false,
    onToggleTranslation: (() -> Unit)? = null,
    /** Read aloud (phase 3); hidden when null. */
    onListen: (() -> Unit)? = null,
    listening: Boolean = false,
    onAskAi: (() -> Unit)? = null,
    /** In-book search; hidden when null (books without text). */
    onSearch: (() -> Unit)? = null,
    /** Where the reader was before the last jump; offered on the progress card. */
    returnPoint: ReturnPoint? = null,
    onReturn: () -> Unit = {},
    /**
     * Reading aids: time or pages left (docs/reading-aids.md), next to the percentage. Read only
     * by the progress card, so a new estimate does not recompose the rest of the menu.
     */
    progressNote: () -> String? = { null },
    /** 「收进书架」 for a previewed article (docs/feeds.md §8); hidden when null. */
    onSaveToLibrary: (() -> Unit)? = null,
    savingToLibrary: Boolean = false,
    /** 「上一篇 / 下一篇」 for an article read from the 「订阅」 list (docs/feeds.md §8.1); hidden when null. */
    articleNavigation: ArticleNavigation? = null,
    /**
     * Starts auto reading (docs/auto-read.md); hidden when null. It sits on the progress card: a
     * book already has six toolbar buttons, and a seventh does not fit a 360 dp wide screen.
     */
    onAutoRead: (() -> Unit)? = null,
) {
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = ZenMotion.enterFromTop,
            exit = ZenMotion.exitToTop,
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            TopAppBar(
                title = {
                    Column {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!chapter.isNullOrBlank()) {
                            Text(
                                chapter,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.reader_back))
                    }
                },
                actions = {
                    if (onSaveToLibrary != null) {
                        IconButton(onClick = onSaveToLibrary, enabled = !savingToLibrary) {
                            Icon(Icons.Rounded.LibraryAdd, stringResource(R.string.reader_preview_save))
                        }
                    }
                    if (onSearch != null) {
                        IconButton(onClick = onSearch) {
                            Icon(Icons.Rounded.Search, stringResource(R.string.reader_search))
                        }
                    }
                    if (onToggleTranslation != null) {
                        IconToggleButton(checked = translating, onCheckedChange = { onToggleTranslation() }) {
                            Icon(
                                Icons.Rounded.Translate,
                                stringResource(if (translating) R.string.reader_translate_page_off else R.string.reader_translate_page_on),
                            )
                        }
                    }
                    BookmarkButton(bookmarked, onToggleBookmark)
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        }

        AnimatedVisibility(
            visible = visible,
            enter = ZenMotion.enterFromBottom,
            exit = ZenMotion.exitToBottom,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ProgressCard(
                    fraction = fraction,
                    onSeek = onSeek,
                    chapterAt = chapterAt,
                    returnPoint = returnPoint,
                    onReturn = onReturn,
                    note = progressNote,
                    onAutoRead = onAutoRead,
                )
                HorizontalFloatingToolbar(expanded = true) {
                    if (articleNavigation != null) {
                        IconButton(
                            onClick = { articleNavigation.onPrevious?.invoke() },
                            enabled = articleNavigation.onPrevious != null && !articleNavigation.busy,
                        ) {
                            Icon(Icons.Rounded.SkipPrevious, stringResource(R.string.reader_prev_article))
                        }
                    }
                    if (onPrevChapter != null) {
                        IconButton(onClick = onPrevChapter) {
                            Icon(Icons.Rounded.SkipPrevious, stringResource(R.string.reader_prev_chapter))
                        }
                    }
                    if (onToc != null) {
                        IconButton(onClick = onToc) {
                            Icon(Icons.AutoMirrored.Rounded.List, stringResource(R.string.reader_toc))
                        }
                    }
                    IconButton(onClick = onTypography) {
                        Icon(Icons.Rounded.FormatSize, stringResource(R.string.reader_typography))
                    }
                    if (onListen != null) {
                        IconToggleButton(checked = listening, onCheckedChange = { onListen() }) {
                            Icon(Icons.Rounded.Headphones, stringResource(R.string.reader_tts_listen))
                        }
                    }
                    if (onAskAi != null) {
                        IconButton(onClick = onAskAi) {
                            Icon(Icons.Rounded.AutoAwesome, stringResource(R.string.ai_ask))
                        }
                    }
                    if (onNextChapter != null) {
                        IconButton(onClick = onNextChapter) {
                            Icon(Icons.Rounded.SkipNext, stringResource(R.string.reader_next_chapter))
                        }
                    }
                    if (articleNavigation != null) {
                        IconButton(
                            onClick = { articleNavigation.onNext?.invoke() },
                            enabled = articleNavigation.onNext != null && !articleNavigation.busy,
                        ) {
                            Icon(Icons.Rounded.SkipNext, stringResource(R.string.reader_next_article))
                        }
                    }
                }
            }
        }
    }
}

/** Adds or removes the bookmark of this page. Shared by the text and the comic reader. */
@Composable
internal fun BookmarkButton(bookmarked: Boolean, onToggle: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    IconToggleButton(
        checked = bookmarked,
        onCheckedChange = { on ->
            haptics.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
            onToggle()
        },
    ) {
        SwapContent(bookmarked) { on ->
            Icon(
                if (on) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                stringResource(if (on) R.string.reader_bookmark_remove else R.string.reader_bookmark_add),
            )
        }
    }
}

@Composable
private fun ProgressCard(
    fraction: Float,
    onSeek: (Float) -> Unit,
    chapterAt: (Float) -> String?,
    returnPoint: ReturnPoint?,
    onReturn: () -> Unit,
    note: () -> String?,
    onAutoRead: (() -> Unit)?,
) {
    // Follow the book while idle; keep the thumb under the finger while dragging.
    var dragging by remember { mutableStateOf<Float?>(null) }
    val value = dragging ?: fraction
    // The chapter letting go would open; a light tick marks every chapter passed.
    val chapter = dragging?.let(chapterAt)
    val haptics = LocalHapticFeedback.current
    val passed = remember { arrayOfNulls<String>(1) }
    LaunchedEffect(chapter) {
        if (chapter != null && passed[0] != null) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        passed[0] = chapter
    }
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "${(value * 100).roundToInt()}%".let { position ->
                        if (chapter != null) "$position · $chapter" else progressLabel(position, note(), dragging != null)
                    },
                    // One line while dragging, so a long chapter name does not move the slider.
                    maxLines = if (dragging != null) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                AnimatedVisibility(visible = returnPoint != null, enter = ZenMotion.popIn, exit = ZenMotion.popOut) {
                    val point = rememberLastNonNull(returnPoint)
                    TextButton(onClick = onReturn) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.reader_return, ((point?.fraction ?: 0f) * 100).roundToInt()))
                    }
                }
                if (onAutoRead != null) AutoReadButton(onAutoRead, iconOnly = returnPoint != null)
            }
            ZenSlider(
                value = value,
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let(onSeek)
                    dragging = null
                },
            )
        }
    }
}

/** [iconOnly] leaves room for 「返回 N%」 next to it. */
@Composable
private fun AutoReadButton(onClick: () -> Unit, iconOnly: Boolean) {
    val label = stringResource(R.string.auto_read)
    if (iconOnly) {
        IconButton(onClick = onClick) {
            Icon(Icons.Rounded.SlowMotionVideo, label, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        }
    } else {
        TextButton(onClick = onClick) {
            Icon(Icons.Rounded.SlowMotionVideo, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text(label, maxLines = 1)
        }
    }
}

/**
 * The progress card's label: [position], then the reading-aids [note] unless the user is
 * [dragging] the slider (the note would describe the old position).
 */
internal fun progressLabel(position: String, note: String?, dragging: Boolean): String =
    if (note == null || dragging) position else "$position · $note"

/**
 * 「上一篇 / 下一篇」 in the reader's toolbar; a null action is shown disabled (an end of the list).
 * [busy] while another article is being opened.
 */
internal data class ArticleNavigation(
    val onPrevious: (() -> Unit)?,
    val onNext: (() -> Unit)?,
    val busy: Boolean,
)

/** Shown while a previewed article is being saved to the library. */
@Composable
internal fun SavingToLibraryChip(visible: Boolean, modifier: Modifier = Modifier) =
    ProgressChip(visible = visible, label = stringResource(R.string.reader_preview_saving), modifier = modifier)

/** A floating chip with a spinner and [label], over the page while something loads. */
@Composable
internal fun ProgressChip(visible: Boolean, label: String, modifier: Modifier = Modifier) {
    AnimatedVisibility(visible = visible, enter = ZenMotion.popIn, exit = ZenMotion.popOut, modifier = modifier) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.secondaryContainer,
            shadowElevation = 3.dp,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.size(10.dp))
                Text(label, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

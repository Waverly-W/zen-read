package com.zenread.feature.reader.aids

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Resources
import android.os.BatteryManager
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.model.BookFormat
import com.zenread.core.model.PageTurnStyle
import com.zenread.core.model.ProgressInfo
import com.zenread.core.model.ReaderSettings
import com.zenread.feature.reader.R
import com.zenread.reader.engine.ReaderController
import com.zenread.reader.engine.ReaderEvent
import com.zenread.reader.engine.ReadingAidsScript
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Progress texts for the page footer (menu hidden) and the progress card (menu open). */
data class ReadingAidsInfo(val footer: String? = null, val card: String? = null)

/**
 * Reading aids of the WebView reader (docs/reading-aids.md): asks the page for its position
 * while "time / pages left" is on, measures the reading pace, and drives focus mode. Returns
 * the progress texts to show; read the value only where they are shown.
 */
@Composable
internal fun rememberReadingAids(
    bookId: Long,
    controller: ReaderController?,
    ready: Boolean,
    location: ReaderEvent.Relocated?,
    settings: ReaderSettings?,
    format: BookFormat?,
    listening: Boolean,
    /** The page moves by itself (docs/auto-read.md): its speed is not the reader's pace. */
    autoReading: Boolean = false,
): State<ReadingAidsInfo> {
    val viewModel: ReadingAidsViewModel = hiltViewModel()
    // A previewed article (id 0) is not a book yet: its pace is not recorded.
    LaunchedEffect(viewModel, bookId) { if (bookId != 0L) viewModel.bind(bookId) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { viewModel.onPause() }

    val info = settings?.progressInfo ?: ProgressInfo.OFF
    val fixedLayout = format == BookFormat.PDF || format == BookFormat.CBZ
    val paginated = settings?.pageTurn != PageTurnStyle.SCROLL
    val wantsPosition = !fixedLayout && (info == ProgressInfo.TIME_LEFT || info == ProgressInfo.PAGES_LEFT)
    val currentUntimed by rememberUpdatedState(listening || autoReading)

    // Position after every move; a newer move cancels the pending query.
    LaunchedEffect(controller, ready, wantsPosition, location) {
        if (controller == null || !ready || !wantsPosition || location == null) return@LaunchedEffect
        delay(POSITION_DELAY_MS)
        ReadingAidsScript.position(controller)?.let { viewModel.onPosition(it, location, currentUntimed) }
    }

    // Pages per byte only hold for one layout.
    val windowSize = LocalWindowInfo.current.containerSize
    val layoutKey = settings?.let {
        listOf(
            it.fontScale, it.lineHeight, it.paragraphSpacing, it.textIndent, it.sideMargin, it.pageTurn,
            it.font, it.latinFont, it.fontWeight, it.columnLayout, windowSize,
        )
    }
    LaunchedEffect(layoutKey) { viewModel.onLayoutChanged() }

    FocusModeEffect(
        controller = controller,
        ready = ready,
        enabled = settings?.focusMode == true && !fixedLayout,
        listening = listening,
    )

    val paceState = viewModel.state.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    // Read only by the footer and the progress card: a new estimate (the position arrives a
    // moment after each page turn) recomposes just those, and the texts are only rebuilt when
    // an input changed.
    return remember(paceState, resources, location, info, fixedLayout, paginated) {
        derivedStateOf { resources.readingAidsInfo(paceState.value, location, info, fixedLayout, paginated) }
    }
}

/** The progress texts for [location] with the paces and position in [state]. */
internal fun Resources.readingAidsInfo(
    state: PaceState,
    location: ReaderEvent.Relocated?,
    info: ProgressInfo,
    fixedLayout: Boolean,
    paginated: Boolean,
): ReadingAidsInfo {
    if (location == null || info == ProgressInfo.OFF) return ReadingAidsInfo()
    if (info == ProgressInfo.PERCENT) return ReadingAidsInfo(footer = "${(location.fraction * 100).roundToInt()}%")
    val paces = state.paces
    val remaining = if (fixedLayout) {
        // A PDF page or comic page is not a screen of text: only this book's own pace fits.
        RemainingReading.fixedLayout(location.section, location.sections, paces.pages?.takeIf { it.fromBook }?.perMinute)
    } else {
        RemainingReading.reflowable(
            chapterPage = location.chapterPage,
            chapterPages = location.chapterPages,
            position = state.position?.takeIf { it.index == location.section - 1 },
            bytePace = paces.bytes?.perMinute,
            // A statistics "page" is a page turn; while scrolling that is not a screen.
            pagePace = paces.pages?.perMinute?.takeIf { paginated },
            pagesPerByte = state.pagesPerByte,
        )
    }
    return readingAidsInfo(remaining, info == ProgressInfo.TIME_LEFT, fixedLayout)
}

/** Turns focus mode on and off in the page; only talks to the page once it was turned on. */
@Composable
private fun FocusModeEffect(controller: ReaderController?, ready: Boolean, enabled: Boolean, listening: Boolean) {
    var applied by remember(controller) { mutableStateOf(false) }
    LaunchedEffect(controller, ready, enabled, listening) {
        if (controller == null || !ready || (!enabled && !applied)) return@LaunchedEffect
        ReadingAidsScript.setFocus(controller, enabled, listening)
        applied = enabled
    }
}

internal fun Resources.readingAidsInfo(remaining: Remaining, time: Boolean, fixedLayout: Boolean): ReadingAidsInfo {
    if (fixedLayout) {
        val text = remaining.bookMinutes?.takeIf { time }?.let { getString(R.string.reading_aids_time_left, duration(it)) }
            ?: remaining.bookPages?.let { getQuantityString(R.plurals.reading_aids_pages_left, it, it) }
        return ReadingAidsInfo(footer = text, card = text)
    }
    val chapter = remaining.chapterMinutes?.takeIf { time }?.let { getString(R.string.reading_aids_chapter_time, duration(it)) }
        ?: remaining.chapterPages?.let {
            if (it == 0) getString(R.string.reading_aids_last_page) else getQuantityString(R.plurals.reading_aids_chapter_pages, it, it)
        }
    val book = remaining.bookMinutes?.takeIf { time }?.let { getString(R.string.reading_aids_book_time, duration(it)) }
        ?: remaining.bookPages?.let { getQuantityString(R.plurals.reading_aids_book_pages, it, it) }
    return ReadingAidsInfo(
        footer = chapter,
        card = listOfNotNull(chapter, book).joinToString(" · ").ifEmpty { null },
    )
}

/** "12 min", "2 h 25 min", "< 1 min". */
internal fun Resources.duration(minutes: Double): String {
    val rounded = RemainingReading.roundMinutes(minutes)
    val hours = rounded / 60
    val rest = rounded % 60
    return when {
        rounded == 0 -> getString(R.string.reading_aids_under_minute)
        hours == 0 -> getString(R.string.reading_aids_minutes, rest)
        rest == 0 -> getString(R.string.reading_aids_hours, hours)
        else -> getString(R.string.reading_aids_hours_minutes, hours, rest)
    }
}

/** The current time in the device's 12/24-hour format, updated on the minute. */
@Composable
internal fun rememberClockText(): String {
    val context = LocalContext.current
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(60_000 - now % 60_000 + 50)
        }
    }
    return remember(now, context) { DateFormat.getTimeFormat(context).format(Date(now)) }
}

/** Battery level in percent while [enabled], from the sticky battery broadcast. */
@Composable
internal fun rememberBatteryPercent(enabled: Boolean): Int? {
    val context = LocalContext.current
    var percent by remember { mutableStateOf<Int?>(null) }
    DisposableEffect(context, enabled) {
        if (!enabled) {
            percent = null
            return@DisposableEffect onDispose { }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                percent = batteryPercent(intent)
            }
        }
        val sticky = ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        sticky?.let { percent = batteryPercent(it) }
        onDispose { context.unregisterReceiver(receiver) }
    }
    return percent
}

private fun batteryPercent(intent: Intent): Int? {
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    return if (level >= 0 && scale > 0) (level * 100f / scale).roundToInt() else null
}

private const val POSITION_DELAY_MS = 120L

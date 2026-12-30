package com.zenread.feature.reader.autoread

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.model.BookFormat
import com.zenread.core.model.PageTurnStyle
import com.zenread.core.model.ReaderSettings
import com.zenread.reader.engine.AutoReadScript
import com.zenread.reader.engine.ReaderController
import com.zenread.reader.engine.ReaderEvent
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How a book auto-reads; null where it is not offered (PDF and comics are pictures of pages). */
internal fun autoReadMode(format: BookFormat?, article: Boolean, settings: ReaderSettings?): AutoReadMode? = when {
    format == null || settings == null || format == BookFormat.PDF || format == BookFormat.CBZ -> null
    article || settings.pageTurn == PageTurnStyle.SCROLL -> AutoReadMode.SCROLL
    else -> AutoReadMode.PAGED
}

/**
 * Moves the page while auto reading runs (docs/auto-read.md), and pauses, holds or stops it when
 * the reader is busy with something else.
 */
@Composable
internal fun AutoReadEffects(
    viewModel: AutoReadViewModel,
    controller: ReaderController?,
    ready: Boolean,
    mode: AutoReadMode?,
    location: ReaderEvent.Relocated?,
    /** Something the app draws over the page is open: the menu, a selection, the contents. */
    covered: Boolean,
    /** This book is being read aloud. */
    listening: Boolean,
    scrollStops: Flow<ReaderEvent.AutoScrollStopped>,
    onNextPage: () -> Unit,
    /** Called now and then while running: reading without touching the screen is still reading. */
    onStillReading: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val currentLocation = rememberUpdatedState(location)
    val currentOnNextPage by rememberUpdatedState(onNextPage)
    val currentOnStillReading by rememberUpdatedState(onStillReading)

    // Sheets, dialogs, menus and the notification shade are windows of their own, so losing the
    // focus covers all of them, whichever feature they belong to.
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(viewModel, covered, focused) { viewModel.hold(AutoReadHold.OVERLAY, covered || !focused) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.pause() }
    LaunchedEffect(viewModel, listening) { if (listening) viewModel.stop() }

    val running = state.phase == AutoReadPhase.RUNNING
    LaunchedEffect(viewModel, controller, ready, running) {
        if (controller == null || !ready || !running) return@LaunchedEffect
        while (true) {
            viewModel.hold(AutoReadHold.FOOTNOTE, AutoReadScript.footnoteOpen(controller))
            delay(FOOTNOTE_POLL_MS)
        }
    }

    LaunchedEffect(viewModel, state.moving) {
        if (!state.moving) return@LaunchedEffect
        while (true) {
            currentOnStillReading()
            val left = viewModel.lastTouchAt + AUTO_READ_IDLE_MS - SystemClock.elapsedRealtime()
            if (left <= 0) break
            delay(left.coerceAtMost(STILL_READING_MS))
        }
        viewModel.pause(AutoReadNotice.IDLE)
    }

    LaunchedEffect(viewModel, controller, ready, mode, state.moving) {
        if (controller == null || !ready || !state.moving) return@LaunchedEffect
        when (mode) {
            null -> viewModel.finish(AutoReadNotice.UNSUPPORTED)
            AutoReadMode.SCROLL -> scroll(viewModel, controller, scrollStops)
            AutoReadMode.PAGED -> turnPages(viewModel, controller, { currentLocation.value }, { currentOnNextPage() })
        }
    }
}

/** Reports touches anywhere on the reader without taking them from what is under the finger. */
internal fun Modifier.autoReadTouches(viewModel: AutoReadViewModel): Modifier = pointerInput(viewModel) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            viewModel.onTouch(down = event.changes.any { it.pressed })
        }
    }
}

/** Turns a page whenever its time is up. Returns at the end of the book; cancelled to pause. */
private suspend fun turnPages(
    viewModel: AutoReadViewModel,
    controller: ReaderController,
    location: () -> ReaderEvent.Relocated?,
    nextPage: () -> Unit,
) {
    viewModel.dwell?.resume(viewModel.state.value.speed)
    // Whether the page about to be seen is there because of us.
    var expected = true
    var last = SystemClock.elapsedRealtime()
    while (true) {
        val here = snapshotFlow(location).first { it != null } ?: continue
        val key = PageKey(here)
        if (viewModel.dwell?.key != key) {
            // Turned by hand, e.g. with the volume keys.
            if (!expected && here.userAction) viewModel.onTouch(viewModel.fingerDown)
            expected = false
            val content = AutoReadScript.page(controller)
            if (content?.fixedLayout == true) return viewModel.finish(AutoReadNotice.UNSUPPORTED)
            viewModel.dwell = PageDwell(key, PagePace.millis(content))
            last = SystemClock.elapsedRealtime()
            continue
        }
        delay(TICK_MS)
        val now = SystemClock.elapsedRealtime()
        val dwell = viewModel.dwell ?: continue
        if (!viewModel.fingerDown) dwell.advance(now - last, viewModel.state.value.speed)
        last = now
        if (!dwell.over || viewModel.fingerDown || location()?.let(::PageKey) != key) continue

        nextPage()
        expected = true
        // Only the last page answers a turn with nothing; elsewhere a chapter may take a while.
        val lastPage = here.section >= here.sections && here.chapterPage >= here.chapterPages
        val turned = withTimeoutOrNull(if (lastPage) LAST_PAGE_WAIT_MS else TURN_WAIT_MS) {
            snapshotFlow { location()?.let(::PageKey) }.first { it != key }
        }
        if (turned == null) return viewModel.finish(AutoReadNotice.END)
    }
}

/**
 * Lets foliate-js scroll. It stops by itself after a jump, a pinch or while a chapter is being
 * laid out, and is started again; the end of the book is final. Returns when done; cancelled to pause.
 */
private suspend fun scroll(
    viewModel: AutoReadViewModel,
    controller: ReaderController,
    stops: Flow<ReaderEvent.AutoScrollStopped>,
) = coroutineScope {
    // One session per run, so a stop reported late by an earlier run is not taken for ours.
    val session = viewModel.nextScrollSession()
    val stopped = Channel<ReaderEvent.AutoScrollStopped>(Channel.UNLIMITED)
    var live = false
    val listener = launch { stops.collect { if (it.session == session) stopped.send(it) } }
    val speeds = launch {
        viewModel.state.map { it.speed }.distinctUntilChanged().drop(1).collect {
            if (live) controller.setAutoScroll(it, session)
        }
    }
    try {
        val retry = ScrollRetry()
        while (true) {
            while (viewModel.fingerDown) delay(TICK_MS)
            val startedAt = SystemClock.elapsedRealtime()
            live = controller.setAutoScroll(viewModel.state.value.speed, session)
            val ranMs = if (live) {
                val stop = stopped.receive()
                live = false
                if (stop.reason == ReaderEvent.AutoScrollStopped.END) {
                    viewModel.finish(AutoReadNotice.END)
                    break
                }
                // Moved by hand, e.g. with the volume keys.
                if (stop.reason == ReaderEvent.AutoScrollStopped.NAVIGATION) viewModel.onTouch(viewModel.fingerDown)
                SystemClock.elapsedRealtime() - startedAt
            } else {
                null
            }
            if (!retry.again(ranMs)) {
                if (retry.everRan) viewModel.pause() else viewModel.finish(AutoReadNotice.UNSUPPORTED)
                break
            }
            delay(RETRY_MS)
        }
    } finally {
        listener.cancel()
        speeds.cancel()
        controller.stopAutoScroll()
    }
}

private const val TICK_MS = 200L
private const val RETRY_MS = 500L
private const val FOOTNOTE_POLL_MS = 700L
private const val STILL_READING_MS = 60_000L
private const val LAST_PAGE_WAIT_MS = 1_500L
private const val TURN_WAIT_MS = 8_000L

package com.zenread.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import com.zenread.core.designsystem.motion.ZenMotion
import kotlinx.coroutines.delay

/**
 * Wraps [provider] so that a screen popped off [backStack] stops taking touches as soon as it
 * has faded out.
 *
 * On Back, `NavDisplay` keeps the leaving screen above the one it returns to until the whole
 * transition has settled (about 0.6 s with the Expressive springs), although [ZenMotion] fades
 * it out within [ZenMotion.EXIT_FADE_MS]. Its Scaffold and Surfaces would swallow every tap in
 * that time: the screen underneath looks ready but needs a second tap, and the first one can
 * even press an invisible button of the leaving screen. Hit testing stops at the topmost screen
 * that has any touch handler under the finger, so the leaving screen must have none.
 *
 * A popped screen's state is discarded anyway, so once it is invisible its content is simply
 * no longer composed and taps reach the screen below. During a predictive back gesture the
 * screen is still on [backStack], so it stays intact if the gesture is cancelled.
 */
internal fun releasePoppedEntries(
    backStack: List<NavKey>,
    provider: (NavKey) -> NavEntry<NavKey>,
): (NavKey) -> NavEntry<NavKey> = { key ->
    val entry = provider(key)
    NavEntry<NavKey>(navEntry = entry) { current: NavKey ->
        ReleaseWhenPopped(popped = current !in backStack) { entry.Content() }
    }
}

@Composable
private fun ReleaseWhenPopped(popped: Boolean, content: @Composable () -> Unit) {
    var released by remember { mutableStateOf(false) }
    LaunchedEffect(popped) {
        if (popped) {
            // Let the fade-out finish; a predictive back gesture may hand over mid-fade.
            delay(ZenMotion.EXIT_FADE_MS + FRAME_MARGIN_MS)
            released = true
        } else {
            released = false
        }
    }
    if (!released) content()
}

private const val FRAME_MARGIN_MS = 30L

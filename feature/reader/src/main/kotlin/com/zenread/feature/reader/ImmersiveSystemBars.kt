package com.zenread.feature.reader

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.zenread.core.designsystem.theme.isAppInDarkTheme
import kotlinx.coroutines.delay

/** Hides system bars while reading; shows them with the reader menu. Shared by the readers. */
@Composable
internal fun ImmersiveSystemBars(showBars: Boolean, darkPage: Boolean) {
    val view = LocalView.current
    val window = (view.context as? Activity)?.window ?: return
    val appDark = isAppInDarkTheme()
    val controller = remember(window) { WindowCompat.getInsetsController(window, view) }
    LaunchedEffect(showBars, darkPage) {
        // BEHAVIOR_DEFAULT keeps the back gesture working while the bars are hidden. With
        // SHOW_TRANSIENT_BARS_BY_SWIPE the first edge swipe only reveals the bars, so leaving
        // the reader took two swipes.
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        controller.isAppearanceLightStatusBars = !darkPage
        controller.isAppearanceLightNavigationBars = !darkPage
        if (showBars) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    // A swipe from the top or bottom edge still reveals the bars, and under BEHAVIOR_DEFAULT
    // they stay; hide them again shortly unless the reader menu wants them. Polled, because
    // Compose's WindowInsets.areSystemBarsVisible does not see this reveal.
    LaunchedEffect(showBars) {
        if (showBars) return@LaunchedEffect
        var shownSince = -1L
        while (true) {
            delay(BARS_POLL_MS)
            val visible = ViewCompat.getRootWindowInsets(view)
                ?.isVisible(WindowInsetsCompat.Type.statusBars()) == true
            shownSince = when {
                !visible -> -1L
                shownSince < 0 -> 0L
                else -> shownSince + BARS_POLL_MS
            }
            if (shownSince >= REVEALED_BARS_TIMEOUT_MS) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
                shownSince = -1L
            }
        }
    }
    DisposableEffect(controller) {
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.isAppearanceLightStatusBars = !appDark
            controller.isAppearanceLightNavigationBars = !appDark
        }
    }
}

private const val REVEALED_BARS_TIMEOUT_MS = 2_500L
private const val BARS_POLL_MS = 500L

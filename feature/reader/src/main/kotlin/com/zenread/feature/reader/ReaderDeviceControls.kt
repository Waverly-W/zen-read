package com.zenread.feature.reader

import android.app.Activity
import android.view.KeyEvent
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import com.zenread.core.model.ReaderSettings
import kotlinx.coroutines.delay

/**
 * Keeps the screen on while reading: for [minutes] after the last interaction (each change of
 * [interactions] restarts the countdown), always ([ReaderSettings.SCREEN_ON_ALWAYS]) or not at
 * all ([ReaderSettings.SCREEN_ON_SYSTEM]). Once the flag is cleared the system's own screen
 * timeout takes over.
 */
@Composable
internal fun KeepScreenOn(minutes: Int, interactions: Int) {
    val view = LocalView.current
    LaunchedEffect(view, minutes, interactions) {
        when {
            minutes == ReaderSettings.SCREEN_ON_SYSTEM -> view.keepScreenOn = false
            minutes < 0 -> view.keepScreenOn = true
            else -> {
                view.keepScreenOn = true
                delay(minutes * 60_000L)
                view.keepScreenOn = false
            }
        }
    }
    DisposableEffect(view) {
        onDispose { view.keepScreenOn = false }
    }
}

/**
 * Turns pages with the volume keys while [enabled]: down for the next page, up for the
 * previous one. Both the press and the release are consumed, so the volume does not change.
 * Holding a key turns one page only.
 *
 * Wraps the window callback, which sees key events before any view does, whichever view (the
 * WebView or a Compose node) has focus. Dialogs and sheets have windows of their own, so the
 * keys keep adjusting the volume while one is open.
 */
@Composable
internal fun VolumeKeyPaging(enabled: Boolean, onPrevious: () -> Unit, onNext: () -> Unit) {
    val view = LocalView.current
    val previous by rememberUpdatedState(onPrevious)
    val next by rememberUpdatedState(onNext)
    DisposableEffect(view, enabled) {
        val window = (view.context as? Activity)?.window
        val base = window?.callback
        if (!enabled || window == null || base == null) return@DisposableEffect onDispose {}
        val wrapper = object : Window.Callback by base {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                val forward = when (event.keyCode) {
                    KeyEvent.KEYCODE_VOLUME_DOWN -> true
                    KeyEvent.KEYCODE_VOLUME_UP -> false
                    else -> return base.dispatchKeyEvent(event)
                }
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    if (forward) next() else previous()
                }
                return true
            }
        }
        window.callback = wrapper
        onDispose {
            // Restore only our own wrapper; something installed after us stays in place.
            if (window.callback === wrapper) window.callback = base
        }
    }
}

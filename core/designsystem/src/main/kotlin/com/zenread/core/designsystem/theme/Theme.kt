package com.zenread.core.designsystem.theme

import androidx.compose.runtime.remember
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.zenread.core.model.DarkStyle
import com.zenread.core.model.ThemeAccent

/**
 * App theme: Material 3 Expressive, wallpaper-based dynamic color on Android 12+ (or one of the
 * [ThemeAccent] presets). [darkStyle] picks how dark mode is drawn: tonal, pure black, or AMOLED
 * (black and greyscale, see AmoledColor.kt).
 */
@Composable
fun ZenReadTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    darkStyle: DarkStyle = DarkStyle.STANDARD,
    accent: ThemeAccent = ThemeAccent.TEAL,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val amoled = darkTheme && darkStyle == DarkStyle.AMOLED
    // Remembered: the dynamic schemes read ~50 system resources each time they are built.
    val colorScheme = remember(context, darkTheme, dynamicColor, darkStyle, accent) {
        when {
            amoled -> AmoledColorScheme
            else -> {
            val base = when {
                dynamicColor && supportsDynamicColor() ->
                    if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                else -> accentColorScheme(accent, darkTheme)
            }
                if (darkTheme && darkStyle == DarkStyle.PURE_BLACK) base.toPureBlack() else base
            }
        }
    }
    val motionScheme = remember { MotionScheme.expressive() }

    CompositionLocalProvider(LocalAppDarkTheme provides darkTheme, LocalAppAmoled provides amoled) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = motionScheme,
            content = content,
        )
    }
}

/** Whether the device has Material You wallpaper colors (Android 12+). */
@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
fun supportsDynamicColor(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

private val LocalAppDarkTheme = staticCompositionLocalOf<Boolean?> { null }

/**
 * Whether the app is drawn dark. This is the user's Settings → Appearance choice, which can differ
 * from the system's dark mode; use it instead of `isSystemInDarkTheme()` inside the app.
 */
@Composable
@ReadOnlyComposable
fun isAppInDarkTheme(): Boolean = LocalAppDarkTheme.current ?: isSystemInDarkTheme()

private val LocalAppAmoled = staticCompositionLocalOf { false }

/** Whether the app is currently drawn in the AMOLED style (dark and [DarkStyle.AMOLED]). */
@Composable
@ReadOnlyComposable
fun isAppAmoled(): Boolean = LocalAppAmoled.current

private fun ColorScheme.toPureBlack() = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0B0B0B),
    surfaceContainer = Color(0xFF121212),
)

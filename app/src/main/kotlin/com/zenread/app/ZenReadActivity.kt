package com.zenread.app

import android.app.ActivityManager
import android.app.ActivityManager.TaskDescription
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.zenread.app.ui.ZenReadApp
import com.zenread.core.datastore.AppearanceSettingsRepository
import com.zenread.core.designsystem.theme.ZenReadTheme
import com.zenread.core.designsystem.theme.supportsDynamicColor
import com.zenread.core.model.DarkStyle
import com.zenread.core.model.ThemeAccent
import com.zenread.feature.widget.WidgetLaunches
import com.zenread.feature.widget.WidgetLink
import com.zenread.reader.engine.ReaderWebViewPool
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * The only activity. It is an [AppCompatActivity] so that the in-app language
 * (`AppCompatDelegate.setApplicationLocales`) also works before Android 13.
 *
 * `.MainActivity` in the manifest is only the alias of the original launcher icon.
 */
@AndroidEntryPoint
class ZenReadActivity : AppCompatActivity() {
    @Inject lateinit var appearanceRepository: AppearanceSettingsRepository
    @Inject lateinit var widgetLaunches: WidgetLaunches
    @Inject lateinit var readerPages: ReaderWebViewPool
    @Inject lateinit var launcherIcons: LauncherIcons

    /** Taps on home-screen widgets, already checked; `ZenReadApp` opens the book or tab. */
    private val widgetLinks = Channel<WidgetLink>(Channel.BUFFERED)
    private val widgetLinkFlow = widgetLinks.receiveAsFlow()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Read the appearance before the first frame so the app never flashes the default theme.
        // The file holds four values; after the first read DataStore serves it from memory.
        val initial = runBlocking { appearanceRepository.settings.first() }
        applySystemBarStyle(initial.themeMode.isDark(systemDark()), initial.darkStyle)
        // Cold start from a widget; after recreation the restored back stack already has it.
        if (savedInstanceState == null) handleWidgetIntent(intent)

        setContent {
            val appearance by appearanceRepository.settings.collectAsStateWithLifecycle(initial)
            val darkTheme = appearance.themeMode.isDark(isSystemInDarkTheme())
            // Status and navigation bar icons follow the app's light/dark choice, not the system's.
            DisposableEffect(darkTheme, appearance.darkStyle) {
                applySystemBarStyle(darkTheme, appearance.darkStyle)
                onDispose {}
            }
            val icon = appearance.launcherIcon(supportsDynamicColor())
            DisposableEffect(icon) {
                showIconInRecents(icon)
                onDispose {}
            }
            ZenReadTheme(
                darkTheme = darkTheme,
                dynamicColor = appearance.dynamicColor,
                darkStyle = appearance.darkStyle,
                accent = appearance.accent,
            ) {
                ZenReadApp(widgetLinks = widgetLinkFlow, hiddenTabs = appearance.hiddenTabs)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Opening a book then skips creating the WebView and loading the reader scripts. The
        // spare page is dropped in the background (memory), so prepare it again on return.
        readerPages.prewarmWhenIdle()
    }

    override fun onStop() {
        super.onStop()
        // The launcher redraws when its entry changes, so do that once the user has left the app.
        if (!isChangingConfigurations) launcherIcons.applyInBackground()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWidgetIntent(intent)
    }

    private fun handleWidgetIntent(intent: Intent?) {
        // Reopening from Recents replays the original intent; that tap was already handled.
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (!widgetLaunches.isWidgetIntent(intent)) return
        lifecycleScope.launch { widgetLaunches.resolve(intent)?.let { widgetLinks.send(it) } }
    }

    /**
     * Recents shows the activity's icon, which is the original one whichever alias is enabled.
     * Given as a bitmap: the launchers that draw Recents do not look at an icon resource.
     */
    @Suppress("DEPRECATION")
    private fun showIconInRecents(icon: ThemeAccent?) {
        val label = getString(R.string.app_name)
        val size = getSystemService(ActivityManager::class.java).launcherLargeIconSize
        val bitmap = icon?.let { getDrawable(it.launcherIconRes())?.toBitmap(size, size) }
        setTaskDescription(TaskDescription(label, bitmap))
    }

    private fun systemDark(): Boolean =
        resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    private fun applySystemBarStyle(dark: Boolean, darkStyle: DarkStyle) {
        // Same scrims as enableEdgeToEdge's defaults (3-button navigation only), except that the
        // black styles get a black bar instead of a grey one.
        val darkScrim = if (darkStyle == DarkStyle.STANDARD) DARK_SCRIM else Color.BLACK
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
            navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, darkScrim) { dark },
        )
        // Window color behind the first frame and between screens; the night resource is tonal.
        val windowColor = if (dark && darkStyle != DarkStyle.STANDARD) Color.BLACK else getColor(R.color.window_background)
        window.setBackgroundDrawable(ColorDrawable(windowColor))
    }

    private companion object {
        val LIGHT_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        val DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
    }
}

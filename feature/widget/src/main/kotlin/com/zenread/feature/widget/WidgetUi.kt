package com.zenread.feature.widget

import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.ImageProvider
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Box
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.material3.ColorProviders
import androidx.glance.text.FontWeight
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.zenread.core.designsystem.theme.accentColorScheme
import com.zenread.core.model.ThemeAccent
import kotlinx.coroutines.launch

/**
 * Material You colors on Android 12+ (Glance's default), the app's teal scheme before that.
 * Light and dark follow the system, like the launcher around the widget.
 */
@Composable
internal fun WidgetTheme(content: @Composable () -> Unit) {
    GlanceTheme(
        colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else FallbackColors,
        content = content,
    )
}

private val FallbackColors = ColorProviders(
    light = accentColorScheme(ThemeAccent.TEAL, dark = false),
    dark = accentColorScheme(ThemeAccent.TEAL, dark = true),
)

/**
 * The widget's rounded background that the whole widget sits on, opening [onClick]. Android 12+
 * clips to the launcher's corner radius; older versions draw a rounded shape instead.
 */
@Composable
internal fun WidgetSurface(
    onClick: Action,
    modifier: GlanceModifier = GlanceModifier,
    padding: Dp = 14.dp,
    content: @Composable () -> Unit,
) {
    val background = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        GlanceModifier
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(android.R.dimen.system_app_widget_background_radius)
    } else {
        GlanceModifier.background(
            ImageProvider(R.drawable.widget_background),
            colorFilter = ColorFilter.tint(GlanceTheme.colors.widgetBackground),
        )
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .then(background)
            .appWidgetBackground()
            .clickable(onClick)
            .padding(padding),
        content = content,
    )
}

/** Opens the app at [link]. */
internal fun openAction(context: Context, link: WidgetLink): Action =
    actionStartActivity(WidgetLinks.intent(context, link))

internal fun textStyle(
    color: ColorProvider,
    size: TextUnit = 13.sp,
    weight: FontWeight = FontWeight.Normal,
) = TextStyle(color = color, fontSize = size, fontWeight = weight)

/**
 * Receiver base: the first widget of any kind starts [WidgetUpdater]; removing the last one of a
 * kind stops it if no widget is left at all.
 */
abstract class ZenWidgetReceiver : GlanceAppWidgetReceiver() {
    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        withUpdater(context) { it.start() }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        withUpdater(context) { it.stopIfUnused() }
    }

    private fun withUpdater(context: Context, block: suspend (WidgetUpdater) -> Unit) {
        val entryPoint = WidgetEntryPoint.get(context)
        val pending = goAsync()
        entryPoint.applicationScope().launch {
            try {
                block(entryPoint.widgetUpdater())
            } finally {
                pending.finish()
            }
        }
    }
}

class ContinueReadingWidgetReceiver : ZenWidgetReceiver() {
    override val glanceAppWidget = ContinueReadingWidget()
}

class TodayReadingWidgetReceiver : ZenWidgetReceiver() {
    override val glanceAppWidget = TodayReadingWidget()
}

class DailyQuoteWidgetReceiver : ZenWidgetReceiver() {
    override val glanceAppWidget = DailyQuoteWidget()
}

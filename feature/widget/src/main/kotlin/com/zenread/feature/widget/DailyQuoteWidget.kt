package com.zenread.feature.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle

/**
 * 随机书摘: one of the reader's highlights, the same all day ([DailyQuotePicker]); the refresh
 * button shows another. Tapping opens the book at the highlight.
 */
class DailyQuoteWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(SHORT, MEDIUM, TALL))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entryPoint = WidgetEntryPoint.get(context)
        val data = entryPoint.widgetDataSource()
        val generation = entryPoint.widgetUpdater().generation(WidgetKind.DAILY_QUOTE)
        val startGeneration = generation.value
        val prefs = getAppWidgetState(context, PreferencesGlanceStateDefinition, id)
        val startShift = QuoteShift.of(prefs, data.currentDay())
        val initial = data.dailyQuote(startShift)
        provideContent {
            val current by generation.collectAsState()
            val shift = QuoteShift.of(currentState(), data.currentDay())
            val quote by produceState(initial, current, shift) {
                if (current != startGeneration || shift != startShift) value = data.dailyQuote(shift)
            }
            WidgetTheme { Content(quote) }
        }
    }

    private companion object {
        val SHORT = DpSize(180.dp, 110.dp)
        val MEDIUM = DpSize(180.dp, 180.dp)
        val TALL = DpSize(180.dp, 260.dp)
    }
}

/** The refresh offset, kept per widget in Glance state; it starts over every day. */
internal object QuoteShift {
    val DAY = longPreferencesKey("quote_day")
    val SHIFT = intPreferencesKey("quote_shift")

    fun of(prefs: Preferences, today: Long): Int = if (prefs[DAY] == today) prefs[SHIFT] ?: 0 else 0
}

/** The refresh button: the next quote in today's ranking, for this widget only. */
class RefreshQuoteAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val today = WidgetEntryPoint.get(context).widgetDataSource().currentDay()
        updateAppWidgetState(context, glanceId) { prefs ->
            prefs[QuoteShift.SHIFT] = QuoteShift.of(prefs, today) + 1
            prefs[QuoteShift.DAY] = today
        }
        DailyQuoteWidget().update(context, glanceId)
    }
}

@Composable
private fun Content(data: DailyQuoteData) {
    val context = LocalContext.current
    val colors = GlanceTheme.colors
    val quote = data.quote
    val link = quote?.let { WidgetLink.Book(it.bookId, it.cfi) } ?: WidgetLink.Library
    val height = LocalSize.current.height
    val quoteLines = when {
        height >= 260.dp -> 9
        height >= 180.dp -> 5
        else -> 2
    }
    WidgetSurface(onClick = openAction(context, link)) {
        Column(GlanceModifier.fillMaxSize()) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_quote),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.primary),
                    modifier = GlanceModifier.size(16.dp),
                )
                Spacer(GlanceModifier.width(6.dp))
                Text(
                    context.getString(R.string.widget_quote_name),
                    style = textStyle(colors.primary, 12.sp, FontWeight.Medium),
                    maxLines = 1,
                    modifier = GlanceModifier.defaultWeight(),
                )
                if (quote != null) {
                    Image(
                        provider = ImageProvider(R.drawable.ic_widget_refresh),
                        contentDescription = context.getString(R.string.widget_quote_refresh),
                        colorFilter = ColorFilter.tint(colors.onSurfaceVariant),
                        modifier = GlanceModifier
                            .size(28.dp)
                            .cornerRadius(14.dp)
                            .clickable(actionRunCallback<RefreshQuoteAction>())
                            .padding(5.dp),
                    )
                }
            }
            Spacer(GlanceModifier.height(6.dp))
            if (quote == null) {
                Spacer(GlanceModifier.defaultWeight())
                Text(
                    context.getString(R.string.widget_quote_empty),
                    style = textStyle(colors.onSurface, 15.sp, FontWeight.Medium),
                    maxLines = 1,
                )
                Text(
                    context.getString(R.string.widget_quote_empty_hint),
                    style = textStyle(colors.onSurfaceVariant, 12.sp),
                    maxLines = 2,
                )
            } else {
                Text(
                    WidgetText.quoteBody(quote),
                    style = TextStyle(color = colors.onSurface, fontSize = 15.sp, fontFamily = FontFamily.Serif),
                    maxLines = quoteLines,
                )
                val note = WidgetText.quoteNote(quote)
                if (note != null && height >= 180.dp) {
                    Spacer(GlanceModifier.height(4.dp))
                    Text(note, style = textStyle(colors.onSurfaceVariant, 12.sp), maxLines = 2)
                }
                Spacer(GlanceModifier.defaultWeight())
                Text(
                    context.getString(R.string.widget_quote_source, WidgetText.displayTitle(quote.bookTitle)),
                    style = textStyle(colors.onSurfaceVariant, 12.sp),
                    maxLines = 1,
                )
            }
        }
    }
}

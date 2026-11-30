package com.zenread.feature.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text

/** 今日阅读: today's minutes, the streak and the daily goal; tapping opens the Stats tab. */
class TodayReadingWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(NARROW, WIDE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entryPoint = WidgetEntryPoint.get(context)
        val data = entryPoint.widgetDataSource()
        val generation = entryPoint.widgetUpdater().generation(WidgetKind.TODAY)
        val startGeneration = generation.value
        val initial = data.todaySummary()
        provideContent {
            val current by generation.collectAsState()
            val summary by produceState(initial, current) {
                if (current != startGeneration) value = data.todaySummary()
            }
            WidgetTheme { Content(summary) }
        }
    }

    private companion object {
        val NARROW = DpSize(110.dp, 110.dp)
        val WIDE = DpSize(220.dp, 110.dp)
    }
}

@Composable
private fun Content(summary: TodaySummary) {
    val context = LocalContext.current
    val colors = GlanceTheme.colors
    val wide = LocalSize.current.width >= 220.dp
    WidgetSurface(onClick = openAction(context, WidgetLink.Stats)) {
        if (wide) {
            Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Column(GlanceModifier.fillMaxHeight()) {
                    Label()
                    Spacer(GlanceModifier.defaultWeight())
                    Minutes(summary)
                }
                Spacer(GlanceModifier.width(16.dp))
                Column(GlanceModifier.defaultWeight().fillMaxHeight()) {
                    Spacer(GlanceModifier.defaultWeight())
                    Details(context, summary)
                }
            }
        } else {
            Column(GlanceModifier.fillMaxSize()) {
                Label()
                Spacer(GlanceModifier.height(2.dp))
                Minutes(summary)
                Spacer(GlanceModifier.defaultWeight())
                Details(context, summary)
            }
        }
    }
}

@Composable
private fun Label() {
    Text(
        LocalContext.current.getString(R.string.widget_today_name),
        style = textStyle(GlanceTheme.colors.primary, 12.sp, FontWeight.Medium),
        maxLines = 1,
    )
}

@Composable
private fun Minutes(summary: TodaySummary) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            summary.minutes.toString(),
            style = textStyle(GlanceTheme.colors.onSurface, 34.sp, FontWeight.Bold),
            maxLines = 1,
        )
        Spacer(GlanceModifier.width(4.dp))
        Text(
            LocalContext.current.getString(R.string.widget_today_minutes_unit),
            style = textStyle(GlanceTheme.colors.onSurfaceVariant, 13.sp),
            maxLines = 1,
            modifier = GlanceModifier.padding(bottom = 6.dp),
        )
    }
}

/** Goal bar and status, then the streak. */
@Composable
private fun Details(context: Context, summary: TodaySummary) {
    val colors = GlanceTheme.colors
    val res = context.resources
    if (summary.goalMinutes != null) {
        LinearProgressIndicator(
            progress = summary.goalFraction,
            modifier = GlanceModifier.fillMaxWidth().height(4.dp),
            color = colors.primary,
            backgroundColor = colors.secondaryContainer,
        )
        Spacer(GlanceModifier.height(4.dp))
    }
    val status = when (summary.status) {
        TodayStatus.NOT_STARTED -> context.getString(R.string.widget_today_not_started)
        TodayStatus.READ -> null
        TodayStatus.GOAL_IN_PROGRESS -> res.getQuantityString(
            R.plurals.widget_today_minutes_left,
            summary.minutesLeft.toInt(),
            summary.minutesLeft.toInt(),
        )
        TodayStatus.GOAL_MET -> context.getString(R.string.widget_today_goal_met)
    }
    if (status != null) {
        Text(status, style = textStyle(colors.onSurfaceVariant, 12.sp), maxLines = 1)
    }
    if (summary.streakDays > 0) {
        Text(
            res.getQuantityString(R.plurals.widget_streak_days, summary.streakDays, summary.streakDays),
            style = textStyle(colors.onSurfaceVariant, 12.sp),
            maxLines = 1,
        )
    }
}

package com.zenread.feature.widget

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 继续阅读: the last book read, with cover and progress; tapping opens it in the reader. */
class ContinueReadingWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(NARROW, WIDE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entryPoint = WidgetEntryPoint.get(context)
        val data = entryPoint.widgetDataSource()
        val generation = entryPoint.widgetUpdater().generation(WidgetKind.CONTINUE_READING)
        val startGeneration = generation.value
        val initial = load(data)
        provideContent {
            val current by generation.collectAsState()
            val state by produceState(initial, current) {
                if (current != startGeneration) value = load(data)
            }
            WidgetTheme { Content(state) }
        }
    }

    private suspend fun load(data: WidgetDataSource): ContinueState {
        val book = data.continueReading()
        val cover = book?.coverPath?.let { withContext(Dispatchers.IO) { CoverBitmaps.load(it) } }
        return ContinueState(book, cover)
    }

    private companion object {
        val NARROW = DpSize(110.dp, 110.dp)
        val WIDE = DpSize(220.dp, 110.dp)
    }
}

private data class ContinueState(val book: ContinueReadingData?, val cover: Bitmap?)

@Composable
private fun Content(state: ContinueState) {
    val context = LocalContext.current
    val book = state.book
    val colors = GlanceTheme.colors
    if (book == null) {
        WidgetSurface(onClick = openAction(context, WidgetLink.Library)) {
            Column(GlanceModifier.fillMaxSize()) {
                Text(
                    context.getString(R.string.widget_continue_name),
                    style = textStyle(colors.primary, 12.sp, FontWeight.Medium),
                    maxLines = 1,
                )
                Spacer(GlanceModifier.defaultWeight())
                Text(
                    context.getString(R.string.widget_continue_empty),
                    style = textStyle(colors.onSurface, 15.sp, FontWeight.Medium),
                    maxLines = 2,
                )
                Text(
                    context.getString(R.string.widget_continue_empty_hint),
                    style = textStyle(colors.onSurfaceVariant, 12.sp),
                    maxLines = 2,
                )
            }
        }
        return
    }
    val wide = LocalSize.current.width >= 220.dp
    WidgetSurface(onClick = openAction(context, WidgetLink.Book(book.bookId))) {
        Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            if (wide) {
                Cover(state.cover, GlanceModifier.width(60.dp).height(90.dp))
                Spacer(GlanceModifier.width(14.dp))
            }
            Column(GlanceModifier.defaultWeight().fillMaxHeight()) {
                Text(
                    context.getString(R.string.widget_continue_name),
                    style = textStyle(colors.primary, 12.sp, FontWeight.Medium),
                    maxLines = 1,
                )
                Spacer(GlanceModifier.height(4.dp))
                Text(
                    book.title,
                    style = textStyle(colors.onSurface, 15.sp, FontWeight.Medium),
                    maxLines = 2,
                )
                if (wide && book.author.isNotBlank()) {
                    Text(book.author, style = textStyle(colors.onSurfaceVariant, 12.sp), maxLines = 1)
                }
                Spacer(GlanceModifier.defaultWeight())
                LinearProgressIndicator(
                    progress = book.percent / 100f,
                    modifier = GlanceModifier.fillMaxWidth().height(4.dp),
                    color = colors.primary,
                    backgroundColor = colors.secondaryContainer,
                )
                Spacer(GlanceModifier.height(4.dp))
                Text(
                    context.getString(R.string.widget_progress, book.percent),
                    style = textStyle(colors.onSurfaceVariant, 12.sp),
                    maxLines = 1,
                )
            }
        }
    }
}

/** The cover, or a book icon on a tinted card when the book has none. */
@Composable
private fun Cover(cover: Bitmap?, modifier: GlanceModifier) {
    if (cover != null) {
        Image(
            provider = ImageProvider(cover),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.cornerRadius(6.dp),
        )
    } else {
        Box(
            modifier = modifier.cornerRadius(6.dp).background(GlanceTheme.colors.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_book),
                contentDescription = null,
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onSecondaryContainer),
                modifier = GlanceModifier.size(28.dp),
            )
        }
    }
}

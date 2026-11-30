package com.zenread.feature.quotecard

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Fixed card geometry: laid out 360 dp wide at 3× density, i.e. 1080 px, on every device. */
internal object QuoteCardSize {
    const val WIDTH_DP = 360
    const val WIDTH_PX = 1080

    /** Font scale is pinned too, so the system text size does not change the exported image. */
    val density = Density(density = WIDTH_PX.toFloat() / WIDTH_DP, fontScale = 1f)
}

enum class QuoteCardStyle(@param:StringRes internal val label: Int) {
    PAPER(R.string.quotecard_style_paper),
    DARK(R.string.quotecard_style_dark),
    ACCENT(R.string.quotecard_style_accent),
    SEPIA(R.string.quotecard_style_sepia),
}

internal data class QuoteCardColors(
    val background: Color,
    val text: Color,
    val secondary: Color,
    val accent: Color,
)

/** Fixed palettes, except [QuoteCardStyle.ACCENT], which follows the app's current theme. */
@Composable
internal fun QuoteCardStyle.colors(): QuoteCardColors = when (this) {
    QuoteCardStyle.PAPER -> QuoteCardColors(
        background = Color(0xFFFBF9F4),
        text = Color(0xFF26241F),
        secondary = Color(0xFF6E6A61),
        accent = Color(0xFFB3874A),
    )
    QuoteCardStyle.DARK -> QuoteCardColors(
        background = Color(0xFF18191B),
        text = Color(0xFFE9E6DF),
        secondary = Color(0xFF9D9A93),
        accent = Color(0xFFD4B074),
    )
    QuoteCardStyle.ACCENT -> MaterialTheme.colorScheme.let {
        QuoteCardColors(
            background = it.primaryContainer,
            text = it.onPrimaryContainer,
            secondary = it.onPrimaryContainer.copy(alpha = 0.72f),
            accent = it.primary,
        )
    }
    QuoteCardStyle.SEPIA -> QuoteCardColors(
        background = Color(0xFFF2E6D0),
        text = Color(0xFF3E3123),
        secondary = Color(0xFF7A6650),
        accent = Color(0xFF9A6433),
    )
}

/**
 * The card itself. Meant to be composed under [QuoteCardSize.density] at [QuoteCardSize.WIDTH_PX]
 * wide; its look then does not depend on the screen.
 */
@Composable
internal fun QuoteCard(
    content: QuoteCardContent,
    showNote: Boolean,
    colors: QuoteCardColors,
    modifier: Modifier = Modifier,
) {
    val quote = remember(content.quote) { QuoteCardText.prepareQuote(content.quote) }
    val note = remember(content.note) { content.note?.let(QuoteCardText::prepareNote).orEmpty() }
    val size = remember(quote) { QuoteCardText.quoteSize(quote) }
    val title = remember(content.bookTitle) { QuoteCardText.displayTitle(content.bookTitle) }

    Column(
        modifier
            .fillMaxWidth()
            .background(colors.background)
            .padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 28.dp),
    ) {
        // The glyph sits high in its line box; let it overflow a shorter slot.
        Text(
            text = "“",
            style = TextStyle(fontFamily = FontFamily.Serif, fontSize = 64.sp, lineHeight = 64.sp),
            color = colors.accent,
            modifier = Modifier.height(40.dp).wrapContentHeight(Alignment.Top, unbounded = true),
        )
        Text(
            text = quote,
            style = TextStyle(
                fontFamily = FontFamily.Serif,
                fontSize = size.fontSp.sp,
                lineHeight = size.lineHeightSp.sp,
                lineBreak = LineBreak.Paragraph,
                hyphens = Hyphens.Auto,
            ),
            color = colors.text,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (showNote && note.isNotEmpty()) {
            Row(Modifier.padding(top = 24.dp).height(IntrinsicSize.Min)) {
                Box(
                    Modifier
                        .width(3.dp)
                        .fillMaxHeight()
                        .background(colors.accent.copy(alpha = 0.6f)),
                )
                Text(
                    text = note,
                    style = TextStyle(fontSize = 15.sp, lineHeight = 24.sp, lineBreak = LineBreak.Paragraph),
                    color = colors.secondary,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
        }
        Spacer(Modifier.height(32.dp))
        Box(Modifier.width(28.dp).height(2.dp).background(colors.accent))
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (title.isNotEmpty()) {
                    Text(
                        text = title,
                        style = TextStyle(
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp,
                            lineHeight = 22.sp,
                        ),
                        color = colors.text,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (content.author.isNotBlank()) {
                    FooterLine(content.author.trim(), 13f, colors.secondary)
                }
                content.chapter?.takeIf { it.isNotBlank() }?.let { chapter ->
                    FooterLine(chapter.trim(), 12f, colors.secondary.copy(alpha = colors.secondary.alpha * 0.8f))
                }
            }
            Text(
                text = stringResource(R.string.quotecard_brand),
                style = TextStyle(fontSize = 11.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Medium),
                color = colors.secondary.copy(alpha = colors.secondary.alpha * 0.8f),
            )
        }
    }
}

@Composable
private fun FooterLine(text: String, sizeSp: Float, color: Color) {
    Text(
        text = text,
        style = TextStyle(fontSize = sizeSp.sp, lineHeight = (sizeSp * 1.4f).sp),
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

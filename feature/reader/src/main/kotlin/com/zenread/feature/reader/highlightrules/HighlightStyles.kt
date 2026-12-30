package com.zenread.feature.reader.highlightrules

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import com.zenread.core.model.HighlightRuleMark
import com.zenread.core.model.HighlightRuleStyle
import com.zenread.core.model.HighlightRuleTone
import com.zenread.core.model.ReadingTheme
import com.zenread.feature.reader.R
import com.zenread.reader.engine.HighlightRuleColors

private fun String.toColor() = Color(toColorInt())

/** Choice of mark (text color, background, underline) and color. */
@Composable
internal fun HighlightStylePicker(
    style: HighlightRuleStyle,
    theme: ReadingTheme,
    onChange: (HighlightRuleStyle) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HighlightOptions(
            options = listOf(
                HighlightRuleMark.TEXT to R.string.highlight_rules_mark_text,
                HighlightRuleMark.BACKGROUND to R.string.highlight_rules_mark_background,
                HighlightRuleMark.UNDERLINE to R.string.highlight_rules_mark_underline,
            ),
            selected = style.mark,
            onSelect = { onChange(style.copy(mark = it)) },
        )
        Row(Modifier.fillMaxWidth()) {
            HighlightRuleTone.entries.forEach { tone ->
                ToneSwatch(tone, theme, selected = style.tone == tone, Modifier.weight(1f)) { onChange(style.copy(tone = tone)) }
            }
        }
    }
}

@Composable
internal fun <T> HighlightOptions(options: List<Pair<T, Int>>, selected: T, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (value, label) ->
            SegmentedButton(
                selected = selected == value,
                onClick = { onSelect(value) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
            ) { Text(stringResource(label), maxLines = 1) }
        }
    }
}

@Composable
private fun ToneSwatch(tone: HighlightRuleTone, theme: ReadingTheme, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val name = stringResource(tone.label)
    Box(
        modifier = modifier
            .height(48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        // On the page's color, so a swatch looks as it will in the book.
        Box(
            Modifier
                .size(34.dp)
                .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                .padding(5.dp)
                .clip(CircleShape)
                .background(HighlightRuleColors.ink(tone, theme.isDark).toColor()),
        )
    }
}

private val HighlightRuleTone.label: Int
    @StringRes get() = when (this) {
        HighlightRuleTone.BLUE -> R.string.highlight_rules_tone_blue
        HighlightRuleTone.TEAL -> R.string.highlight_rules_tone_teal
        HighlightRuleTone.GREEN -> R.string.highlight_rules_tone_green
        HighlightRuleTone.ORANGE -> R.string.highlight_rules_tone_orange
        HighlightRuleTone.RED -> R.string.highlight_rules_tone_red
        HighlightRuleTone.PURPLE -> R.string.highlight_rules_tone_purple
        HighlightRuleTone.GRAY -> R.string.highlight_rules_tone_gray
    }

/** [text] on the page's color with [ranges] drawn in [style], as `::highlight()` does in the book. */
@Composable
internal fun HighlightSample(
    text: String,
    ranges: List<IntRange>,
    style: HighlightRuleStyle,
    theme: ReadingTheme,
    modifier: Modifier = Modifier,
) {
    val ink = HighlightRuleColors.ink(style.tone, theme.isDark).toColor()
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        buildAnnotatedString {
            append(text)
            val span = when (style.mark) {
                HighlightRuleMark.TEXT -> SpanStyle(color = ink)
                HighlightRuleMark.BACKGROUND -> SpanStyle(background = ink.copy(alpha = HighlightRuleColors.backgroundAlpha(theme.isDark)))
                HighlightRuleMark.UNDERLINE -> return@buildAnnotatedString
            }
            ranges.forEach { addStyle(span, it.first, it.last + 1) }
        },
        style = MaterialTheme.typography.bodyLarge,
        color = theme.text.toColor(),
        onTextLayout = { layout = it },
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .background(theme.background.toColor())
            .padding(12.dp)
            .drawBehind {
                // Compose underlines only in the text's own color.
                val lines = layout?.takeIf { style.mark == HighlightRuleMark.UNDERLINE } ?: return@drawBehind
                val end = lines.layoutInput.text.length
                ranges.forEach { range ->
                    range.filter { it < end }.groupBy(lines::getLineForOffset).forEach { (line, offsets) ->
                        val y = lines.getLineBaseline(line) + 3.dp.toPx()
                        val boxes = offsets.map(lines::getBoundingBox)
                        drawLine(ink, Offset(boxes.minOf { it.left }, y), Offset(boxes.maxOf { it.right }, y), 2.dp.toPx())
                    }
                }
            },
    )
}

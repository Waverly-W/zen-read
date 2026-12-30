package com.zenread.feature.reader

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import com.zenread.core.designsystem.component.IndentSelector
import com.zenread.core.designsystem.component.ZenSlider
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.core.model.PageTurnSpeed
import com.zenread.core.model.PageTurnStyle
import com.zenread.core.model.ReaderSettings
import com.zenread.core.model.ReadingTheme
import com.zenread.feature.fonts.FontSettingRow
import com.zenread.feature.reader.aids.ReadingAidOptions
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun TypographySheet(
    settings: ReaderSettings,
    onChange: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onDismiss: () -> Unit,
    /**
     * A web article: its own typography (`ArticleTypography`), always scrolled, so page turn,
     * first-line indent and columns are not offered.
     */
    article: Boolean = false,
    /** PDF only: switch this book to the comic reader. */
    onReadAsComic: (() -> Unit)? = null,
    /** PDFs and their text versions: rows at the top (docs/pdf-reflow.md). */
    pdf: (@Composable () -> Unit)? = null,
    /** Row of the in-text highlight rules (docs/highlight-rules.md); null where they do not work. */
    highlightRules: (@Composable () -> Unit)? = null,
    /** Rows added by other features, at the end. */
    extra: @Composable () -> Unit = {},
) {
    // No scrim: the page above the sheet shows each change in its true colors.
    ModalBottomSheet(onDismissRequest = onDismiss, scrimColor = Color.Transparent) {
        Column(
            // Scrolls when the rows do not fit, e.g. in landscape.
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            pdf?.invoke()

            if (onReadAsComic != null) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.reader_read_as_comic_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(onClick = onReadAsComic, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.reader_read_as_comic))
                    }
                }
            }

            if (article) {
                Text(
                    stringResource(R.string.reader_article_layout_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Section(R.string.reader_theme) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ReadingTheme.entries.forEach { theme ->
                        ThemeSwatch(theme, selected = settings.theme == theme) {
                            onChange { it.copy(theme = theme) }
                        }
                    }
                }
            }

            // Opens the font picker sheet (feature:fonts).
            FontSettingRow(articles = article)

            Section(R.string.reader_font_size) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalIconButton(
                        onClick = { onChange { it.copy(fontScale = (it.fontScale - 0.1f).coerceAtLeast(ReaderSettings.FONT_SCALE_MIN)) } },
                        enabled = settings.fontScale > ReaderSettings.FONT_SCALE_MIN + 0.01f,
                    ) { Icon(Icons.Rounded.Remove, stringResource(R.string.reader_smaller)) }
                    Text(
                        text = "${(settings.fontScale * 100).roundToInt()}%",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    FilledTonalIconButton(
                        onClick = { onChange { it.copy(fontScale = (it.fontScale + 0.1f).coerceAtMost(ReaderSettings.FONT_SCALE_MAX)) } },
                        enabled = settings.fontScale < ReaderSettings.FONT_SCALE_MAX - 0.01f,
                    ) { Icon(Icons.Rounded.Add, stringResource(R.string.reader_larger)) }
                }
            }

            Section(R.string.reader_line_height, value = String.format(Locale.ROOT, "%.1f", settings.lineHeight)) {
                ZenSlider(
                    value = settings.lineHeight,
                    onValueChange = { v -> onChange { it.copy(lineHeight = (v * 10).roundToInt() / 10f) } },
                    valueRange = ReaderSettings.LINE_HEIGHT_MIN..ReaderSettings.LINE_HEIGHT_MAX,
                    steps = 13,
                )
            }

            Section(R.string.reader_paragraph_spacing, value = emLabel(settings.paragraphSpacing)) {
                ZenSlider(
                    value = settings.paragraphSpacing,
                    onValueChange = { v -> onChange { it.copy(paragraphSpacing = (v * 4).roundToInt() / 4f) } },
                    valueRange = ReaderSettings.PARAGRAPH_SPACING_MIN..ReaderSettings.PARAGRAPH_SPACING_MAX,
                    steps = 11,
                )
            }

            if (!article) {
                Section(R.string.reader_text_indent) {
                    IndentSelector(
                        value = settings.textIndent,
                        options = ReaderSettings.TEXT_INDENT_OPTIONS,
                        onSelect = { v -> onChange { it.copy(textIndent = v) } },
                    )
                }
            }

            Section(R.string.reader_margins, value = "${settings.sideMargin.roundToInt()}%") {
                ZenSlider(
                    value = settings.sideMargin,
                    onValueChange = { v -> onChange { it.copy(sideMargin = v.roundToInt().toFloat()) } },
                    valueRange = ReaderSettings.SIDE_MARGIN_MIN..ReaderSettings.SIDE_MARGIN_MAX,
                    steps = 13,
                )
            }

            // One child of the outer column, so the speed's spacing opens and closes with it.
            if (!article) Column {
                Section(R.string.reader_page_turn) {
                    val options = listOf(
                        PageTurnStyle.SLIDE to R.string.reader_turn_slide,
                        PageTurnStyle.CURL to R.string.reader_turn_curl,
                        PageTurnStyle.SCROLL to R.string.reader_turn_scroll,
                        PageTurnStyle.NONE to R.string.reader_turn_none,
                    )
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        options.forEachIndexed { index, (style, label) ->
                            SegmentedButton(
                                selected = settings.pageTurn == style,
                                onClick = { onChange { it.copy(pageTurn = style) } },
                                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                            ) { Text(stringResource(label)) }
                        }
                    }
                }
                // Turns without animation have no speed.
                AnimatedVisibility(
                    visible = settings.pageTurn != PageTurnStyle.NONE,
                    enter = ZenMotion.expand,
                    exit = ZenMotion.collapse,
                ) {
                    Section(R.string.reader_page_turn_speed, Modifier.padding(top = 20.dp)) {
                        val options = listOf(
                            PageTurnSpeed.SLOW to R.string.reader_turn_speed_slow,
                            PageTurnSpeed.STANDARD to R.string.reader_turn_speed_standard,
                            PageTurnSpeed.FAST to R.string.reader_turn_speed_fast,
                            PageTurnSpeed.FASTEST to R.string.reader_turn_speed_fastest,
                        )
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            options.forEachIndexed { index, (speed, label) ->
                                SegmentedButton(
                                    selected = settings.pageTurnSpeed == speed,
                                    onClick = { onChange { it.copy(pageTurnSpeed = speed) } },
                                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                                ) { Text(stringResource(label), maxLines = 1) }
                            }
                        }
                    }
                }
            }

            ReaderDisplayOptions(settings, onChange, columns = !article)
            highlightRules?.invoke()
            ReadingAidOptions(settings, onChange)
            extra()
        }
    }
}

@Composable
private fun Section(
    @StringRes title: Int,
    modifier: Modifier = Modifier,
    value: String? = null,
    content: @Composable () -> Unit,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row {
            Text(
                stringResource(title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            if (value != null) {
                Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
        content()
    }
}

@Composable
private fun ThemeSwatch(theme: ReadingTheme, selected: Boolean, onClick: () -> Unit) {
    val motion = MaterialTheme.motionScheme
    val ring by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        motion.fastEffectsSpec(),
        label = "ring",
    )
    val ringWidth by animateDpAsState(if (selected) 3.dp else 1.dp, motion.fastEffectsSpec(), label = "ring-width")
    val name = stringResource(theme.label)
    Box(
        modifier = Modifier
            .size(48.dp)
            .border(ringWidth, ring, CircleShape)
            .padding(4.dp)
            .clip(CircleShape)
            .background(
                if (theme == ReadingTheme.AUTO) MaterialTheme.colorScheme.surfaceContainerHighest else theme.background.toColor(),
            )
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        if (theme == ReadingTheme.AUTO) {
            Icon(Icons.Rounded.BrightnessAuto, contentDescription = null)
        } else {
            // A sample of the text color, not a label.
            Text("A", color = theme.text.toColor(), fontWeight = FontWeight.Medium, modifier = Modifier.clearAndSetSemantics {})
        }
    }
}

private val ReadingTheme.label: Int
    @StringRes get() = when (this) {
        ReadingTheme.AUTO -> R.string.reader_theme_auto
        ReadingTheme.PAPER -> R.string.reader_theme_paper
        ReadingTheme.SEPIA -> R.string.reader_theme_sepia
        ReadingTheme.GREEN -> R.string.reader_theme_green
        ReadingTheme.NIGHT -> R.string.reader_theme_night
        ReadingTheme.BLACK -> R.string.reader_theme_black
    }

private fun String.toColor() = Color(toColorInt())

/** 1.25 → "1.25 em", 1.0 → "1 em". */
internal fun emLabel(value: Float): String =
    String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.') + " em"

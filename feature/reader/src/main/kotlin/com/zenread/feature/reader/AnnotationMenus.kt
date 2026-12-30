package com.zenread.feature.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ManageSearch
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FindReplace
import androidx.compose.material.icons.rounded.FormatColorFill
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.FormatUnderlined
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zenread.core.designsystem.component.highlightColorName
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.core.model.AnnotationType
import com.zenread.core.model.HighlightColor
import com.zenread.feature.quotecard.R as QuoteCardR
import com.zenread.reader.engine.PageRect

/** Menu shown for a fresh text selection. */
@Composable
internal fun SelectionMenu(
    visible: Boolean,
    rect: PageRect,
    overlapsMarks: Boolean,
    onMark: (AnnotationType, HighlightColor) -> Unit,
    onNote: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onTranslate: (() -> Unit)? = null,
    /** Read aloud from the selection (phase 3); hidden when null. */
    onReadAloud: (() -> Unit)? = null,
    onAskAi: (() -> Unit)? = null,
    /** Opens the quote card sheet for the selection; hidden when null. */
    onShareCard: (() -> Unit)? = null,
    /** The reader's names for highlight colors, RRGGBB → name (docs/annotation-library.md). */
    colorNames: Map<String, String> = emptyMap(),
    /** Spoiler-free AI lookup of the selection (docs/ai-lookup.md); hidden when null. */
    onLookup: (() -> Unit)? = null,
    /** Writes a text rule for the selection (docs/text-rules.md); hidden when null. */
    onTextRule: (() -> Unit)? = null,
) {
    AnchoredMenu(rect, visible) {
        MenuCard {
            ColorRow(selected = null, names = colorNames) { onMark(AnnotationType.HIGHLIGHT, it) }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp))
            // Up to ten buttons. Eight fit in a line on most phones and wrap on narrower ones; more
            // are split into two even lines, so no single button is left on the second.
            val buttons = 3 + listOf(onTranslate, onAskAi, onLookup, onReadAloud, onShareCard, onTextRule).count { it != null } +
                (if (overlapsMarks) 1 else 0)
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                maxItemsInEachRow = if (buttons > 8) 5 else Int.MAX_VALUE,
            ) {
                IconButton(onClick = { onMark(AnnotationType.UNDERLINE, HighlightColor.DEFAULT) }) {
                    Icon(Icons.Rounded.FormatUnderlined, stringResource(R.string.reader_underline))
                }
                IconButton(onClick = onNote) { Icon(Icons.Rounded.EditNote, stringResource(R.string.reader_add_note)) }
                IconButton(onClick = onCopy) { Icon(Icons.Rounded.ContentCopy, stringResource(R.string.reader_copy)) }
                if (onTranslate != null) {
                    IconButton(onClick = onTranslate) { Icon(Icons.Rounded.Translate, stringResource(R.string.reader_translate)) }
                }
                if (onAskAi != null) {
                    IconButton(onClick = onAskAi) { Icon(Icons.Rounded.AutoAwesome, stringResource(R.string.ai_ask)) }
                }
                if (onLookup != null) {
                    IconButton(onClick = onLookup) {
                        Icon(Icons.AutoMirrored.Rounded.ManageSearch, stringResource(R.string.lookup_action))
                    }
                }
                if (onReadAloud != null) {
                    IconButton(onClick = onReadAloud) {
                        Icon(Icons.Rounded.Headphones, stringResource(R.string.reader_tts_read_from_here))
                    }
                }
                if (overlapsMarks) {
                    IconButton(onClick = onDelete) { Icon(Icons.Rounded.Delete, stringResource(R.string.reader_delete_mark)) }
                }
                if (onShareCard != null) {
                    IconButton(onClick = onShareCard) {
                        Icon(Icons.Rounded.FormatQuote, stringResource(QuoteCardR.string.quotecard_action))
                    }
                }
                if (onTextRule != null) {
                    IconButton(onClick = onTextRule) {
                        Icon(Icons.Rounded.FindReplace, stringResource(R.string.reader_text_rule_action))
                    }
                }
            }
        }
    }
}

/** Menu shown when an existing highlight or underline is tapped. */
@Composable
internal fun AnnotationMenu(
    visible: Boolean,
    rect: PageRect,
    type: AnnotationType,
    color: String,
    onRestyle: (AnnotationType, HighlightColor) -> Unit,
    onNote: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    /** Opens the quote card sheet for this annotation; hidden when null. */
    onShareCard: (() -> Unit)? = null,
    /** The annotation's tags, shown above the buttons (docs/annotation-library.md). */
    tags: List<String> = emptyList(),
    /** Opens the editor with the tag field focused; hidden when null. */
    onEditTags: (() -> Unit)? = null,
    /** The reader's names for highlight colors, RRGGBB → name. */
    colorNames: Map<String, String> = emptyMap(),
) {
    val current = HighlightColor.entries.firstOrNull { it.hex.equals(color, ignoreCase = true) }
    AnchoredMenu(rect, visible) {
        MenuCard {
            ColorRow(selected = current, names = colorNames) { onRestyle(type, it) }
            if (tags.isNotEmpty()) {
                Text(
                    text = tags.joinToString("  ") { "#$it" },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp),
                )
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                val other = if (type == AnnotationType.UNDERLINE) AnnotationType.HIGHLIGHT else AnnotationType.UNDERLINE
                IconButton(onClick = { onRestyle(other, current ?: HighlightColor.DEFAULT) }) {
                    if (other == AnnotationType.UNDERLINE) {
                        Icon(Icons.Rounded.FormatUnderlined, stringResource(R.string.reader_underline))
                    } else {
                        Icon(Icons.Rounded.FormatColorFill, stringResource(R.string.reader_highlight))
                    }
                }
                IconButton(onClick = onNote) { Icon(Icons.Rounded.EditNote, stringResource(R.string.reader_add_note)) }
                IconButton(onClick = onCopy) { Icon(Icons.Rounded.ContentCopy, stringResource(R.string.reader_copy)) }
                IconButton(onClick = onDelete) { Icon(Icons.Rounded.Delete, stringResource(R.string.reader_delete_mark)) }
                if (onShareCard != null) {
                    IconButton(onClick = onShareCard) {
                        Icon(Icons.Rounded.FormatQuote, stringResource(QuoteCardR.string.quotecard_action))
                    }
                }
                if (onEditTags != null) {
                    IconButton(onClick = onEditTags) {
                        Icon(Icons.Rounded.Sell, stringResource(com.zenread.core.designsystem.R.string.tags_title))
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuCard(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
        tonalElevation = 2.dp,
    ) {
        // Intrinsic width: the divider must match the rows instead of stretching the card.
        Column(Modifier.width(IntrinsicSize.Max).padding(vertical = 4.dp)) { content() }
    }
}

/**
 * The highlight colors. Each is announced by its name (the reader's own from [names], else
 * the plain color name); when the reader has named any color, names also show under them.
 */
@Composable
private fun ColorRow(
    selected: HighlightColor?,
    names: Map<String, String> = emptyMap(),
    onPick: (HighlightColor) -> Unit,
) {
    val labelled = names.isNotEmpty()
    // The touch areas (44 dp) meet, with the 32 dp dots inside them.
    Row(
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(if (labelled) 4.dp else 0.dp),
    ) {
        HighlightColor.entries.forEach { color ->
            val isSelected = color == selected
            val name = highlightColorName(color.hex, names)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = if (labelled) Modifier.width(52.dp) else Modifier,
            ) {
                val motion = MaterialTheme.motionScheme
                val ring by animateColorAsState(
                    MaterialTheme.colorScheme.onSurface.copy(alpha = if (isSelected) 1f else 0f),
                    motion.fastEffectsSpec(),
                    label = "ring",
                )
                val inset by animateDpAsState(if (isSelected) 5.dp else 2.dp, motion.fastEffectsSpec(), label = "inset")
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onPick(color) })
                        .semantics { contentDescription = name }
                        .padding(6.dp)
                        .border(width = 3.dp, color = ring, shape = CircleShape)
                        .padding(inset)
                        .background(color.toComposeColor(), CircleShape),
                )
                if (labelled) {
                    Text(
                        text = names[color.hex].orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }
            }
        }
    }
}

internal fun HighlightColor.toComposeColor() = Color(0xFF000000 or hex.toLong(16))

internal fun hexColor(hex: String) = Color(0xFF000000 or (hex.toLongOrNull(16) ?: 0xF6C945))

/**
 * Places its single child just above [rect] (normalized page coordinates), or below it
 * when there is no room above. Only the child takes touches; the page stays interactive.
 * The child pops in and out with [ZenMotion.popIn] / [ZenMotion.popOut].
 */
@Composable
private fun AnchoredMenu(rect: PageRect, visible: Boolean, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val gap = with(density) { 12.dp.roundToPx() }
    val edge = with(density) { 8.dp.roundToPx() }
    val topSafe = WindowInsets.statusBarsIgnoringVisibility.getTop(density) + edge
    Layout(
        content = {
            AnimatedVisibility(visible = visible, enter = ZenMotion.popIn, exit = ZenMotion.popOut) { content() }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        // Nothing to place once the exit animation has finished.
        val menuWidth = (width - 2 * edge).coerceAtLeast(0)
        val menu = measurables.firstOrNull()?.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = menuWidth))
            ?: return@Layout layout(width, height) {}
        val centerX = ((rect.left + rect.right) / 2f * width).toInt()
        val x = (centerX - menu.width / 2).coerceIn(edge, (width - menu.width - edge).coerceAtLeast(edge))
        val above = (rect.top * height).toInt() - menu.height - gap
        val below = (rect.bottom * height).toInt() + gap
        val y = if (above >= topSafe) above else below.coerceAtMost(height - menu.height - edge)
        layout(width, height) { menu.place(x, y) }
    }
}

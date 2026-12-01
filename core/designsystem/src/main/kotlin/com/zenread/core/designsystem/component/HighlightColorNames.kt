package com.zenread.core.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.zenread.core.designsystem.R
import com.zenread.core.model.HighlightColor

/**
 * What to call the highlight color [hex] (RRGGBB): the reader's own name from [names]
 * (keyed by upper-case RRGGBB), else the plain color name.
 */
@Composable
fun highlightColorName(hex: String, names: Map<String, String>): String {
    names[hex.uppercase()]?.let { return it }
    return defaultHighlightColorName(hex)
}

/** The plain name of a highlight color ("Yellow"), or `#RRGGBB` for a color not in the menu. */
@Composable
fun defaultHighlightColorName(hex: String): String =
    when (HighlightColor.entries.firstOrNull { it.hex.equals(hex, ignoreCase = true) }) {
        HighlightColor.YELLOW -> stringResource(R.string.highlight_color_yellow)
        HighlightColor.GREEN -> stringResource(R.string.highlight_color_green)
        HighlightColor.BLUE -> stringResource(R.string.highlight_color_blue)
        HighlightColor.PINK -> stringResource(R.string.highlight_color_pink)
        HighlightColor.PURPLE -> stringResource(R.string.highlight_color_purple)
        null -> stringResource(R.string.highlight_color_other, hex.uppercase())
    }

/** RRGGBB to an opaque color; unparsable values fall back to the default yellow. */
fun highlightComposeColor(hex: String) = Color(0xFF000000 or (hex.toLongOrNull(16) ?: 0xF6C945))

package com.zenread.reader.engine

import com.zenread.core.model.HighlightRuleMark
import com.zenread.core.model.HighlightRuleStyle
import com.zenread.core.model.HighlightRuleTone

/**
 * Colors of the in-text highlight rules. One set for the light reading themes and one for the dark
 * ones; `HighlightRuleColorsTest` checks the contrast on every theme.
 */
object HighlightRuleColors {
    /** Text or underline color as `#RRGGBB`. */
    fun ink(tone: HighlightRuleTone, dark: Boolean): String = when (tone) {
        HighlightRuleTone.BLUE -> if (dark) "#93B8F2" else "#1F4FA3"
        HighlightRuleTone.TEAL -> if (dark) "#7CC7CD" else "#005F66"
        HighlightRuleTone.GREEN -> if (dark) "#8CC79A" else "#1B6330"
        HighlightRuleTone.ORANGE -> if (dark) "#E5AC6B" else "#8A4600"
        HighlightRuleTone.RED -> if (dark) "#F0938C" else "#A8201A"
        HighlightRuleTone.PURPLE -> if (dark) "#CBA6EA" else "#6D3A96"
        HighlightRuleTone.GRAY -> if (dark) "#8E8E8E" else "#5F5F5F"
    }

    /** Opacity of a background in [ink]; the text on it keeps the theme's color. */
    fun backgroundAlpha(dark: Boolean): Float = if (dark) 0.24f else 0.15f

    /** Declarations for `::highlight()`, limited to what `custom-highlight.js` lets through. */
    fun css(style: HighlightRuleStyle, dark: Boolean): String {
        val ink = ink(style.tone, dark)
        return when (style.mark) {
            HighlightRuleMark.TEXT -> "color:$ink"
            HighlightRuleMark.BACKGROUND -> {
                val (r, g, b) = listOf(1, 3, 5).map { ink.substring(it, it + 2).toInt(16) }
                "background-color:rgba($r,$g,$b,${backgroundAlpha(dark)})"
            }
            HighlightRuleMark.UNDERLINE ->
                "text-decoration-line:underline;text-decoration-style:solid;" +
                    "text-decoration-color:$ink;text-decoration-thickness:2px"
        }
    }
}

package com.zenread.reader.engine

import com.zenread.core.model.HighlightRuleMark
import com.zenread.core.model.HighlightRuleStyle
import com.zenread.core.model.HighlightRuleTone
import com.zenread.core.model.ReadingTheme
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightRuleColorsTest {
    private val themes = ReadingTheme.entries - ReadingTheme.AUTO

    private fun rgb(hex: String) = listOf(1, 3, 5).map { hex.substring(it, it + 2).toInt(16) / 255.0 }

    private fun luminance(rgb: List<Double>): Double {
        val (r, g, b) = rgb.map { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun contrast(a: List<Double>, b: List<Double>): Double {
        val (light, dark) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }

    @Test
    fun `text colors are legible on every theme`() {
        for (theme in themes) for (tone in HighlightRuleTone.entries) {
            val ratio = contrast(rgb(HighlightRuleColors.ink(tone, theme.isDark)), rgb(theme.background))
            assertTrue("$tone on $theme: $ratio", ratio >= 4.5)
        }
    }

    @Test
    fun `the theme's text stays legible on every background`() {
        for (theme in themes) for (tone in HighlightRuleTone.entries) {
            val alpha = HighlightRuleColors.backgroundAlpha(theme.isDark).toDouble()
            val background = rgb(HighlightRuleColors.ink(tone, theme.isDark)).zip(rgb(theme.background)) { ink, page ->
                ink * alpha + page * (1 - alpha)
            }
            val ratio = contrast(rgb(theme.text), background)
            assertTrue("$tone behind $theme: $ratio", ratio >= 4.5)
        }
    }

    @Test
    fun `each mark sets only its own properties`() {
        fun css(mark: HighlightRuleMark) = HighlightRuleColors.css(HighlightRuleStyle(mark, HighlightRuleTone.BLUE), dark = false)
        assertEquals("color:#1F4FA3", css(HighlightRuleMark.TEXT))
        assertEquals("background-color:rgba(31,79,163,0.15)", css(HighlightRuleMark.BACKGROUND))
        assertTrue(css(HighlightRuleMark.UNDERLINE).startsWith("text-decoration-line:underline;"))
    }
}

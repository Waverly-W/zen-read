package com.zenread.core.designsystem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmoledColorSchemeTest {
    private val scheme = AmoledColorScheme

    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance() + 0.05
        val lb = b.luminance() + 0.05
        return (maxOf(la, lb) / minOf(la, lb)).toDouble()
    }

    @Test
    fun backgroundsAreTrueBlack() {
        listOf(
            scheme.background, scheme.surface, scheme.surfaceDim,
            scheme.surfaceContainerLowest, scheme.surfaceContainerLow, scheme.scrim,
        ).forEach { assertEquals(Color.Black, it) }
        // Black tint = no tonal elevation overlay on elevated surfaces.
        assertEquals(Color.Black, scheme.surfaceTint)
    }

    @Test
    fun accentsAndSurfacesHaveNoHue() {
        listOf(
            scheme.primary, scheme.primaryContainer, scheme.secondary, scheme.secondaryContainer,
            scheme.tertiary, scheme.tertiaryContainer, scheme.onSurface, scheme.onSurfaceVariant,
            scheme.surfaceContainer, scheme.surfaceContainerHigh, scheme.surfaceContainerHighest,
            scheme.outline, scheme.outlineVariant, scheme.inverseSurface,
        ).forEach { c -> assertTrue("$c is not grey", c.red == c.green && c.green == c.blue) }
    }

    @Test
    fun textIsDimmedButMeetsWcagAa() {
        assertTrue(scheme.onSurface.luminance() < 0.7f)
        val pairs = listOf(
            scheme.primary to scheme.onPrimary,
            scheme.primaryContainer to scheme.onPrimaryContainer,
            scheme.secondary to scheme.onSecondary,
            scheme.secondaryContainer to scheme.onSecondaryContainer,
            scheme.tertiary to scheme.onTertiary,
            scheme.tertiaryContainer to scheme.onTertiaryContainer,
            scheme.error to scheme.onError,
            scheme.errorContainer to scheme.onErrorContainer,
            scheme.surface to scheme.onSurface,
            scheme.surfaceContainerHighest to scheme.onSurface,
            scheme.surfaceContainerHighest to scheme.onSurfaceVariant,
            scheme.inverseSurface to scheme.inverseOnSurface,
        )
        pairs.forEach { (bg, fg) ->
            val ratio = contrast(bg, fg)
            assertTrue("$fg on $bg contrast $ratio", ratio >= 4.5)
        }
    }
}

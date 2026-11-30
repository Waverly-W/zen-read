package com.zenread.core.designsystem.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

// DarkStyle.AMOLED: a fixed greyscale scheme, independent of the accent and of dynamic color.
//
// - Every background and low surface is #000000, so those pixels stay off on an OLED panel.
// - Higher containers (cards, sheets, fields) are only just above black, enough to keep their shape.
// - No hue anywhere except error; accents are greys, so nothing on screen glows in a color.
// - Text is dimmed (#CCCCCC instead of near-white) but keeps WCAG AA on every container
//   (checked by AmoledColorSchemeTest).
// - surfaceTint is black, which turns off Material's tonal elevation overlay.

private val Black = Color(0xFF000000)

internal val AmoledColorScheme = darkColorScheme(
    primary = Color(0xFFBDBDBD),
    onPrimary = Black,
    primaryContainer = Color(0xFF1C1C1C),
    onPrimaryContainer = Color(0xFFD0D0D0),
    inversePrimary = Color(0xFF474747),
    secondary = Color(0xFFA6A6A6),
    onSecondary = Black,
    secondaryContainer = Color(0xFF1A1A1A),
    onSecondaryContainer = Color(0xFFC6C6C6),
    tertiary = Color(0xFFB0B0B0),
    onTertiary = Black,
    tertiaryContainer = Color(0xFF1E1E1E),
    onTertiaryContainer = Color(0xFFC8C8C8),
    background = Black,
    onBackground = Color(0xFFCCCCCC),
    surface = Black,
    onSurface = Color(0xFFCCCCCC),
    surfaceVariant = Color(0xFF1A1A1A),
    onSurfaceVariant = Color(0xFF999999),
    surfaceTint = Black,
    inverseSurface = Color(0xFFBDBDBD),
    inverseOnSurface = Black,
    error = Color(0xFFE5948B),
    onError = Black,
    errorContainer = Color(0xFF3A1714),
    onErrorContainer = Color(0xFFE5B4AE),
    outline = Color(0xFF5E5E5E),
    outlineVariant = Color(0xFF2B2B2B),
    scrim = Black,
    surfaceBright = Color(0xFF1F1F1F),
    surfaceDim = Black,
    surfaceContainerLowest = Black,
    surfaceContainerLow = Black,
    surfaceContainer = Color(0xFF0A0A0A),
    surfaceContainerHigh = Color(0xFF121212),
    surfaceContainerHighest = Color(0xFF1A1A1A),
    primaryFixed = Color(0xFFD0D0D0),
    primaryFixedDim = Color(0xFFBDBDBD),
    onPrimaryFixed = Black,
    onPrimaryFixedVariant = Color(0xFF333333),
    secondaryFixed = Color(0xFFC6C6C6),
    secondaryFixedDim = Color(0xFFA6A6A6),
    onSecondaryFixed = Black,
    onSecondaryFixedVariant = Color(0xFF2E2E2E),
    tertiaryFixed = Color(0xFFC8C8C8),
    tertiaryFixedDim = Color(0xFFB0B0B0),
    onTertiaryFixed = Black,
    onTertiaryFixedVariant = Color(0xFF303030),
)

package com.zenread.core.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * How much of the bottom of a screen is covered by content floating over it (the home screen's
 * read-aloud mini player), measured from the bottom of the screen's content area. Scrolling
 * lists add it to their bottom content padding so their last items can scroll clear of it;
 * otherwise those items stay under the floating content and taps on them reach it instead.
 */
val LocalFloatingBottomInset = compositionLocalOf { 0.dp }

/**
 * Bottom content padding for a list that already leaves [own] for itself (a floating action
 * button, say): whichever is larger, since floating content stacks above the button.
 */
@Composable
@ReadOnlyComposable
fun floatingBottomPadding(own: Dp): Dp = maxOf(own, LocalFloatingBottomInset.current)

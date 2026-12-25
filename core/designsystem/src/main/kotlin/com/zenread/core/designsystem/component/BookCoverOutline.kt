package com.zenread.core.designsystem.component

import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/** A hairline around a book cover, so a white cover does not dissolve into a light page (or a black one into a dark page). */
@Composable
fun Modifier.coverOutline(shape: Shape): Modifier =
    border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), shape)

package com.zenread.core.designsystem.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.zenread.core.designsystem.motion.ZenMotion

/** A small icon or label that changes with [state] in place, e.g. play / pause or bookmark on / off. */
@Composable
fun <T> SwapContent(state: T, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
    val motion = MaterialTheme.motionScheme
    AnimatedContent(
        targetState = state,
        modifier = modifier,
        transitionSpec = { ZenMotion.swapIcon(motion) },
        contentAlignment = Alignment.Center,
        label = "swap",
    ) { content(it) }
}

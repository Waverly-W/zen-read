package com.zenread.core.designsystem.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.zenread.core.designsystem.motion.ZenMotion

/** A screen's top bar that turns into a search field while [searching] and back. */
@Composable
fun SearchableTopBar(
    searching: Boolean,
    searchBar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    titleBar: @Composable () -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    AnimatedContent(
        targetState = searching,
        transitionSpec = { ZenMotion.switchBars(motion) },
        modifier = modifier,
        label = "top-bar",
    ) { search -> if (search) searchBar() else titleBar() }
}

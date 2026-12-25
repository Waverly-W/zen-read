package com.zenread.core.designsystem.component

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

/** Emits when the home tab that is already open is tapped again; provided by the home screen. */
val LocalTabReselected = staticCompositionLocalOf<Flow<Unit>> { emptyFlow() }

/** Runs [action] when the open tab is tapped again, by custom to go back to the top of its list. */
@Composable
fun OnTabReselected(action: suspend () -> Unit) {
    val reselected = LocalTabReselected.current
    val current by rememberUpdatedState(action)
    LaunchedEffect(reselected) { reselected.collectLatest { current() } }
}

/** Back to the first item, with the large title of [bar] unfolded again. */
suspend fun LazyListState.returnToTop(bar: TopAppBarScrollBehavior? = null) = coroutineScope {
    launch { bar?.unfold() }
    // From far down, jump most of the way: scrolling past hundreds of rows takes too long.
    if (firstVisibleItemIndex > FAR_ITEMS) scrollToItem(FAR_ITEMS)
    animateScrollToItem(0)
}

/** [LazyListState.returnToTop] for a grid. */
suspend fun LazyGridState.returnToTop(bar: TopAppBarScrollBehavior? = null) = coroutineScope {
    launch { bar?.unfold() }
    if (firstVisibleItemIndex > FAR_ITEMS) scrollToItem(FAR_ITEMS)
    animateScrollToItem(0)
}

private suspend fun TopAppBarScrollBehavior.unfold() {
    AnimationState(initialValue = state.heightOffset).animateTo(0f) { state.heightOffset = value }
    state.contentOffset = 0f
}

private const val FAR_ITEMS = 30

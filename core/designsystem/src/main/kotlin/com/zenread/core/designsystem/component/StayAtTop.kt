package com.zenread.core.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember

/**
 * Keeps a list that is at its top there when [content] changes, and takes it there when [order]
 * (the search, the filters, the sorting) does. A lazy list otherwise holds on to its first visible
 * item, and follows it down when others come in above it.
 *
 * [content] is compared by identity; null while it is loading, which leaves a restored position alone.
 */
@Composable
fun StayAtTop(content: Any?, order: Any?, atTop: () -> Boolean, toTop: () -> Unit) {
    val seen = remember { arrayOf(content, order) }
    SideEffect {
        val (before, orderBefore) = seen
        if (before === content) return@SideEffect
        seen[0] = content
        seen[1] = order
        if (before != null && content != null && (orderBefore != order || atTop())) toTop()
    }
}

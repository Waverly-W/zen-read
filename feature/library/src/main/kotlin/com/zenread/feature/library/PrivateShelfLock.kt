package com.zenread.feature.library

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.zenread.core.designsystem.component.rememberScreenLockCheck

/**
 * Returns an action that opens the private shelf: right away when [locked] is off or the device
 * has no screen lock, otherwise after the system's screen-lock check. Cancelling or failing leaves
 * the shelf closed.
 */
@Composable
internal fun rememberPrivateShelfOpener(locked: Boolean, onOpen: () -> Unit): () -> Unit {
    val check = rememberScreenLockCheck(
        title = stringResource(R.string.library_private_unlock_title),
        subtitle = stringResource(R.string.library_private_unlock_subtitle),
        onPassed = onOpen,
    )
    return if (locked) check else onOpen
}

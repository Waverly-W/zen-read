package com.zenread.feature.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zenread.core.designsystem.motion.rememberLastNonNull
import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import com.zenread.data.ai.ChatClient
import com.zenread.core.designsystem.motion.ZenMotion
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** When the reader offers a recap ("前情提要") on opening a book (ARCHITECTURE.md §22). */
internal object RecapOffer {
    /** Away at least this long. */
    const val MIN_DAYS = 3

    /** Page turns after which the reader has clearly read on and the offer goes away. */
    const val READ_ON_PAGES = 3

    private const val DAY_MS = 24 * 60 * 60 * 1000L

    /**
     * Whole days since [book] was last read, if a recap makes sense: read before, at least
     * [MIN_DAYS] ago, somewhere in the middle (not just started, not finished), and with text.
     */
    fun daysAway(book: Book, now: Long): Int? {
        val last = book.lastReadAt ?: return null
        if (book.format == BookFormat.CBZ) return null
        if (book.progress !in 0.02f..0.98f) return null
        val days = ((now - last) / DAY_MS).toInt()
        return days.takeIf { it >= MIN_DAYS }
    }

    /** Counts the reader's page turns; the opening relocation is not one of them. */
    class ReadOnCounter {
        private var turns = 0

        /** Returns true once the reader has turned [READ_ON_PAGES] pages. */
        fun onPageTurn(): Boolean = ++turns >= READ_ON_PAGES
    }
}

@HiltViewModel
internal class RecapOfferViewModel @Inject constructor(chat: ChatClient) : ViewModel() {
    /** Offer only when an AI service is set up. */
    val available: StateFlow<Boolean> = chat.isConfigured
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
}

/** "It has been 5 days — see a recap?" over the page; opens the AI panel with the recap skill. */
@Composable
internal fun RecapChip(
    daysAway: Int?,
    visible: Boolean,
    onRecap: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: RecapOfferViewModel = hiltViewModel(),
) {
    val available by viewModel.available.collectAsStateWithLifecycle()
    AnimatedVisibility(
        visible = visible && available && daysAway != null,
        enter = ZenMotion.popIn,
        exit = ZenMotion.popOut,
        modifier = modifier,
    ) {
        val days = rememberLastNonNull(daysAway) ?: return@AnimatedVisibility
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.tertiaryContainer,
            shadowElevation = 3.dp,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
                TextButton(onClick = onRecap) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        pluralStringResource(R.plurals.reader_recap_offer, days, days),
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.reader_recap_dismiss), modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

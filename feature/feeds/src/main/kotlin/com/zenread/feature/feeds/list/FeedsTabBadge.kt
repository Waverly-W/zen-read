package com.zenread.feature.feeds.list

import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zenread.feature.feeds.R
import com.zenread.feature.feeds.data.FeedsGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** Whether new unread articles arrived since the 「订阅」 list was last on screen. */
@HiltViewModel
class FeedsTabBadgeViewModel @Inject constructor(gateway: FeedsGateway) : ViewModel() {
    val hasNew: StateFlow<Boolean> = gateway.observeHasNew()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
}

/** Whether new unread articles arrived since the 「订阅」 list was last on screen (docs/feeds.md §9). */
@Composable
fun rememberFeedsTabHasNew(): Boolean {
    val viewModel: FeedsTabBadgeViewModel = hiltViewModel()
    val hasNew by viewModel.hasNew.collectAsStateWithLifecycle()
    return hasNew
}

/**
 * The 「订阅」 tab's icon with a dot for [hasNew]. A dot rather than a count: the unread backlog is
 * not a debt, and its number is on the chips inside. The navigation bar hides the icon from
 * screen readers, so the tab itself should say [feedsTabNewArticlesDescription].
 */
@Composable
fun FeedsTabIcon(hasNew: Boolean, icon: @Composable () -> Unit) {
    if (hasNew) BadgedBox(badge = { Badge() }) { icon() } else icon()
}

/** 「有新文章」, for the tab's state description while the dot shows. */
@Composable
fun feedsTabNewArticlesDescription(): String = stringResource(R.string.feeds_tab_new_articles)

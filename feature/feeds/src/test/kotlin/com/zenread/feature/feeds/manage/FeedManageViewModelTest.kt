package com.zenread.feature.feeds.manage

import com.zenread.data.feeds.repo.FeedSummary
import com.zenread.data.feeds.work.FeedRefreshResult
import com.zenread.data.feeds.work.RefreshOutcome
import com.zenread.data.feeds.work.RefreshSummary
import com.zenread.feature.feeds.testing.FakeFeedsGateway
import com.zenread.feature.feeds.testing.feedEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FeedManageViewModelTest {
    private val gateway = FakeFeedsGateway()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        gateway.feeds.value = listOf(
            summary(1, "Beta", errors = 2),
            summary(2, "Alpha", errors = 0),
            summary(3, "alpha failing", errors = 1),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun summary(id: Long, title: String, errors: Int) =
        FeedSummary(feedEntity(id, title = title).copy(errorCount = errors, lastError = if (errors > 0) "HTTP 404" else null), emptySet(), 0)

    @Test
    fun failingListsOnlyFailingFeedsByTitle() = runTest {
        val vm = FeedManageViewModel(gateway)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.failing.collect {} }
        assertEquals(listOf(3L, 1L), vm.failing.value.map { it.feed.id })
    }

    @Test
    fun theBannerOpensOnTheFailingFilterOnce() {
        val vm = FeedManageViewModel(gateway)
        vm.initFilter(failingOnly = true)
        assertTrue(vm.failingOnly.value)
        vm.setFailingOnly(false)
        // Coming back to the screen (same ViewModel) keeps the user's choice.
        vm.initFilter(failingOnly = true)
        assertFalse(vm.failingOnly.value)
    }

    @Test
    fun retryAllRefreshesTheFailingFeedsAndReportsWhatStillFails() = runTest {
        val vm = FeedManageViewModel(gateway)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.failing.collect {} }
        gateway.refreshIdsSummary = RefreshSummary(
            listOf(
                FeedRefreshResult(1, RefreshOutcome.UPDATED),
                FeedRefreshResult(3, RefreshOutcome.FAILED, error = "HTTP 404"),
            ),
        )
        vm.retryAllFailing()
        assertEquals(setOf(1L, 3L), gateway.refreshed.single().toSet())
        assertEquals(FeedManageEvent.Retried(tried = 2, stillFailing = 1), vm.eventFlow.first())
        assertTrue(vm.retrying.value.isEmpty())
    }

    @Test
    fun aSkippedFeedStillCountsAsFailing() = runTest {
        val vm = FeedManageViewModel(gateway)
        // Paused by Retry-After: refresh() leaves it out of the results.
        gateway.refreshIdsSummary = RefreshSummary(emptyList())
        vm.retry(listOf(1L))
        assertEquals(FeedManageEvent.Retried(tried = 1, stillFailing = 1), vm.eventFlow.first())
    }

    @Test
    fun unsubscribeAllRemovesOnlyFailingFeeds() = runTest {
        val vm = FeedManageViewModel(gateway)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.failing.collect {} }
        vm.setFailingOnly(true)
        vm.unsubscribeAllFailing()
        assertEquals(listOf(3L, 1L), gateway.unsubscribed)
        assertEquals(FeedManageEvent.Unsubscribed(2), vm.eventFlow.first())
        assertFalse(vm.failingOnly.value)
    }
}

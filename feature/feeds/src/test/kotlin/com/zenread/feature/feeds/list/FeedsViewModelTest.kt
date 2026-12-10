package com.zenread.feature.feeds.list

import com.zenread.data.feeds.repo.ItemFilter
import com.zenread.data.feeds.repo.ReadFilter
import com.zenread.data.feeds.save.SaveFailure
import com.zenread.data.feeds.save.SaveResult
import com.zenread.data.feeds.work.FeedRefreshResult
import com.zenread.data.feeds.work.RefreshOutcome
import com.zenread.data.feeds.work.RefreshSummary
import com.zenread.feature.feeds.testing.FakeFeedsGateway
import com.zenread.feature.feeds.testing.feedEntity
import com.zenread.feature.feeds.testing.itemEntity
import com.zenread.feature.feeds.testing.row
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
class FeedsViewModelTest {
    private val gateway = FakeFeedsGateway()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = FeedsViewModel(gateway, FeedReadingQueue(ArticleOpener(gateway)))

    @Test
    fun filterChipsReachTheQuery() = runTest {
        val vm = viewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.items.collect {} }
        assertEquals(ItemFilter() to FeedsViewModel.PAGE, gateway.itemQueries.last())

        vm.selectFolder(5)
        assertEquals(ItemFilter(ReadFilter.UNREAD, folderId = 5), gateway.itemQueries.last().first)

        // A feed chip replaces the folder chip.
        vm.selectFeed(7)
        assertEquals(ItemFilter(ReadFilter.UNREAD, feedId = 7), gateway.itemQueries.last().first)

        // Read / unread keeps the chip.
        vm.setRead(ReadFilter.READ)
        assertEquals(ItemFilter(ReadFilter.READ, feedId = 7), gateway.itemQueries.last().first)

        // Tapping the selected chip again shows everything.
        vm.selectFeed(7)
        assertEquals(ItemFilter(ReadFilter.READ), gateway.itemQueries.last().first)
    }

    @Test
    fun pagingGrowsTheLimitAndFilterResetsIt() = runTest {
        gateway.rows.value = (1L..120L).map { row(it) }
        val vm = viewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.items.collect {} }
        assertEquals(50, vm.items.value.items?.size)
        assertTrue(vm.items.value.canLoadMore)

        vm.loadMore()
        assertEquals(100, vm.items.value.items?.size)
        vm.loadMore()
        assertEquals(120, vm.items.value.items?.size)
        assertFalse(vm.items.value.canLoadMore)

        vm.selectFolder(3)
        assertEquals(FeedsViewModel.PAGE, gateway.itemQueries.last().second)
    }

    @Test
    fun markAboveUsesTheCurrentList() = runTest {
        val vm = viewModel()
        vm.selectFolder(2)
        val events = mutableListOf<FeedsEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.eventFlow.collect { events += it } }

        vm.markAboveRead(10)

        assertEquals(listOf(10L to ItemFilter(ReadFilter.UNREAD, folderId = 2)), gateway.markAbove)
        assertEquals(FeedsEvent.MarkedMany(3), events.single())
    }

    @Test
    fun markAllUsesTheCurrentChip() = runTest {
        val vm = viewModel()
        vm.selectFeed(4)

        vm.markAllRead()

        assertEquals(listOf(ItemFilter(ReadFilter.UNREAD, feedId = 4)), gateway.markAll)
    }

    @Test
    fun swipeLeftTogglesReadState() = runTest {
        val vm = viewModel()
        vm.toggleRead(row(1))
        vm.toggleRead(row(2, seenAt = 9))

        assertEquals(listOf(1L), gateway.seen)
        assertEquals(listOf(2L), gateway.unseen)
    }

    @Test
    fun swipeRightSavesAndRecordsTheBook() = runTest {
        gateway.feedEntities[1] = feedEntity(1)
        gateway.items[1] = itemEntity(1)
        gateway.saveResult = SaveResult.Saved(77, alreadyExisted = false)
        val vm = viewModel()
        val events = mutableListOf<FeedsEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.eventFlow.collect { events += it } }

        vm.saveToShelf(1)

        assertEquals(listOf(1L to 77L), gateway.savedBooks)
        assertEquals(listOf(1L), gateway.seen)
        assertEquals(FeedsEvent.Saved(77, alreadyExisted = false), events.single())
    }

    @Test
    fun failedSaveRecordsNothing() = runTest {
        gateway.items[1] = itemEntity(1)
        gateway.saveResult = SaveResult.Failed(SaveFailure.NETWORK)
        val vm = viewModel()
        val events = mutableListOf<FeedsEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.eventFlow.collect { events += it } }

        vm.saveToShelf(1)

        assertTrue(gateway.savedBooks.isEmpty())
        assertEquals(FeedsEvent.SaveFailed(SaveFailure.NETWORK), events.single())
    }

    @Test
    fun openEmitsTheTarget() = runTest {
        gateway.items[1] = itemEntity(1, savedBookId = 3)
        gateway.existingBooks += 3L
        gateway.items[2] = itemEntity(2)
        val vm = viewModel()

        vm.open(1)
        assertEquals(FeedsEvent.Open(1, OpenTarget.Book(3)), vm.eventFlow.first())
        vm.open(2)
        val preview = vm.eventFlow.first() as FeedsEvent.Open
        assertTrue(preview.target is OpenTarget.Preview)
    }

    @Test
    fun openRemembersTheListOnScreenForTheReader() = runTest {
        gateway.rows.value = listOf(row(4), row(2), row(9))
        (listOf(4L, 2L, 9L)).forEach { gateway.items[it] = itemEntity(it) }
        val queue = FeedReadingQueue(ArticleOpener(gateway))
        val vm = FeedsViewModel(gateway, queue)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.items.collect {} }

        vm.open(2)
        vm.eventFlow.first()

        assertEquals(com.zenread.core.model.FeedNeighbours(previous = 4, next = 9), queue.neighbours(2))
    }

    @Test
    fun overviewCountsUnreadPerFolderAndInAll() {
        fun summary(id: Long, folders: Set<Long>, unread: Int) =
            com.zenread.data.feeds.repo.FeedSummary(feedEntity(id), folders, unread)
        val overview = FeedsOverview(
            feeds = listOf(summary(1, setOf(10), 3), summary(2, setOf(10, 20), 5), summary(3, emptySet(), 7)),
            folders = emptyList(),
        )

        assertEquals(15, overview.unreadTotal)
        assertEquals(8, overview.unreadIn(10))
        assertEquals(5, overview.unreadIn(20))
        assertEquals(0, overview.unreadIn(30))
        assertEquals(7, overview.unreadOf(3))
        assertEquals(0, overview.unreadOf(99))
    }

    @Test
    fun listOnScreenClearsTheTabDot() = runTest {
        gateway.hasNew.value = true
        val badge = FeedsTabBadgeViewModel(gateway)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { badge.hasNew.collect {} }
        assertTrue(badge.hasNew.value)

        viewModel().onListSeen()

        assertEquals(1, gateway.listSeenCalls)
        assertFalse(badge.hasNew.value)
    }

    @Test
    fun openingTheTabRefreshesStaleFeedsOnceWhenSubscribed() = runTest {
        val vm = viewModel()
        vm.onShown()
        assertEquals(0, gateway.refreshStaleCalls)

        val withFeeds = FakeFeedsGateway().apply {
            feeds.value = listOf(com.zenread.data.feeds.repo.FeedSummary(feedEntity(1), emptySet(), 0))
        }
        val vm2 = FeedsViewModel(withFeeds, FeedReadingQueue(ArticleOpener(withFeeds)))
        vm2.onShown()
        vm2.onShown()
        assertEquals(1, withFeeds.refreshStaleCalls)
        assertEquals(0, withFeeds.refreshAllCalls)
    }

    @Test
    fun pullToRefreshReportsNewItemsFailuresAndErrors() = runTest {
        val vm = viewModel()
        gateway.refreshSummary = RefreshSummary(
            listOf(
                FeedRefreshResult(1, RefreshOutcome.UPDATED, newItems = 3),
                FeedRefreshResult(2, RefreshOutcome.FAILED, error = "HTTP 500"),
            ),
        )
        vm.refresh()
        assertEquals(FeedsEvent.Refreshed(newItems = 3, failed = 1), vm.eventFlow.first())

        gateway.refreshError = IllegalStateException("boom")
        vm.refresh()
        assertEquals(FeedsEvent.Refreshed(0, 0, error = true), vm.eventFlow.first())
    }

    @Test
    fun pullToRefreshIsIgnoredWhileARefreshRuns() = runTest {
        val vm = viewModel()
        gateway.refreshingFlow.value = true
        vm.refresh()
        assertEquals(0, gateway.refreshAllCalls)
    }

    @Test
    fun unsubscribeFromAnArticleClearsItsFeedChip() = runTest {
        val vm = viewModel()
        vm.selectFeed(7)
        vm.unsubscribe(7, "Feed 7")
        assertEquals(listOf(7L), gateway.unsubscribed)
        assertEquals(ItemFilter(ReadFilter.UNREAD), vm.filter.value)
        assertEquals(FeedsEvent.Unsubscribed("Feed 7"), vm.eventFlow.first())
    }
}

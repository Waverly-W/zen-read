package com.zenread.feature.feeds.add

import com.zenread.data.feeds.discovery.DiscoveryResult
import com.zenread.data.feeds.discovery.DiscoverySource
import com.zenread.data.feeds.discovery.FeedCandidate
import com.zenread.data.feeds.fetch.FetchResult
import com.zenread.data.feeds.parser.FeedFormat
import com.zenread.data.feeds.parser.ParsedFeed
import com.zenread.data.feeds.settings.FeedSettings
import com.zenread.feature.feeds.testing.FakeFeedsGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AddFeedViewModelTest {
    private val gateway = FakeFeedsGateway()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun resolvesInput() {
        assertEquals(FeedInput.Blank, FeedInput.resolve("  ", ""))
        assertEquals(FeedInput.Address("example.com", fromRoute = false), FeedInput.resolve(" example.com ", ""))
        assertEquals(FeedInput.Address("https://hnrss.org/frontpage", fromRoute = false), FeedInput.resolve("https://hnrss.org/frontpage", "https://hub.example.com"))
        assertEquals(FeedInput.RouteWithoutInstance, FeedInput.resolve("/bilibili/user/video/2267573", ""))
        assertEquals(
            FeedInput.Address("https://hub.example.com/bilibili/user/video/2267573", fromRoute = true),
            FeedInput.resolve("/bilibili/user/video/2267573", "https://hub.example.com"),
        )
    }

    @Test
    fun routeWithoutInstanceAsksForSettingsWithoutNetwork() = runTest {
        val vm = AddFeedViewModel(gateway)

        vm.find("/github/issue/DIYgod/RSSHub")

        assertEquals(AddFeedState.NeedsRssHubInstance, vm.state.value)
        assertTrue(gateway.finds.isEmpty())
    }

    @Test
    fun routeUsesTheConfiguredInstance() = runTest {
        gateway.settingsFlow.value = FeedSettings(rssHubInstance = "https://hub.example.com")
        val vm = AddFeedViewModel(gateway)

        vm.find("/github/issue/DIYgod/RSSHub")

        assertEquals(listOf("https://hub.example.com/github/issue/DIYgod/RSSHub"), gateway.finds)
        assertEquals(AddFeedState.NotFound, vm.state.value)
    }

    @Test
    fun failureIsReported() = runTest {
        gateway.findResult = DiscoveryResult.Failed(FetchResult.Failed(FetchResult.Reason.HTTP, httpCode = 404))
        val vm = AddFeedViewModel(gateway)

        vm.find("https://example.com")

        assertEquals(AddFeedState.Failed(FetchResult.Reason.HTTP, 404), vm.state.value)
    }

    @Test
    fun subscribeWithFoldersThenRefreshes() = runTest {
        val candidate = FeedCandidate(
            url = "https://example.com/feed.xml",
            title = "Example",
            siteUrl = null,
            iconUrl = null,
            latestItemTitle = "Hello",
            source = DiscoverySource.DIRECT,
            feed = ParsedFeed(FeedFormat.RSS, "Example", null, null, null, null, emptyList()),
        )
        gateway.findResult = DiscoveryResult.Found(listOf(candidate))
        val vm = AddFeedViewModel(gateway)
        vm.find("example.com")
        assertEquals(AddFeedState.Found(listOf(candidate)), vm.state.value)

        vm.toggleFolder(3)
        vm.toggleFolder(4)
        vm.toggleFolder(3)
        vm.subscribe(candidate)

        assertEquals(42L, vm.subscribed.first())
        assertEquals(candidate to setOf(4L), gateway.subscribed.single())
        assertEquals(listOf(listOf(42L)), gateway.backgroundRefreshes)
    }
}

package com.zenread.feature.reader

import com.zenread.core.model.FeedArticle
import com.zenread.core.model.FeedArticleNavigator
import com.zenread.core.model.FeedNeighbours
import java.util.Optional
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FeedSequenceViewModelTest {
    /** Items 1..5 in order; [openable] can open, the rest give null. */
    private class FakeNavigator(private val ids: List<Long> = listOf(1, 2, 3, 4, 5)) : FeedArticleNavigator {
        var openable: Set<Long> = ids.toSet()
        val opened = mutableListOf<Long>()
        var gate: CompletableDeferred<Unit>? = null

        override fun neighbours(feedItemId: Long): FeedNeighbours? {
            val i = ids.indexOf(feedItemId).takeIf { it >= 0 } ?: return null
            return FeedNeighbours(ids.getOrNull(i - 1), ids.getOrNull(i + 1))
        }

        override suspend fun open(feedItemId: Long): FeedArticle? {
            opened += feedItemId
            gate?.await()
            return if (feedItemId in openable) FeedArticle.Book(feedItemId, feedItemId * 10) else null
        }
    }

    private val navigator = FakeNavigator()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(itemId: Long, nav: FeedArticleNavigator? = navigator) =
        FeedSequenceViewModel(itemId, Optional.ofNullable(nav))

    @Test
    fun neighboursComeFromTheNavigator() {
        assertEquals(FeedNeighbours(null, 2), viewModel(1).state.value.neighbours)
        assertEquals(FeedNeighbours(2, 4), viewModel(3).state.value.neighbours)
        // Not in the list (opened from elsewhere, or the process was restarted): no buttons.
        assertNull(viewModel(42).state.value.neighbours)
        assertNull(viewModel(3, nav = null).state.value.neighbours)
    }

    @Test
    fun nextAndPreviousOpenTheNeighbour() = runTest {
        val vm = viewModel(3)

        vm.next()
        assertEquals(FeedSequenceEvent.Open(FeedArticle.Book(4, 40)), vm.events.first())
        vm.previous()
        assertEquals(FeedSequenceEvent.Open(FeedArticle.Book(2, 20)), vm.events.first())
        assertFalse(vm.state.value.opening)
    }

    @Test
    fun itemsThatCannotOpenAreSkipped() = runTest {
        navigator.openable = setOf(1, 5)
        val vm = viewModel(2)

        vm.next()

        assertEquals(FeedSequenceEvent.Open(FeedArticle.Book(5, 50)), vm.events.first())
        assertEquals(listOf(3L, 4L, 5L), navigator.opened)
    }

    @Test
    fun nothingToOpenReportsFailure() = runTest {
        navigator.openable = emptySet()
        val vm = viewModel(3)

        vm.next()

        assertEquals(FeedSequenceEvent.Failed, vm.events.first())
        assertEquals(listOf(4L, 5L), navigator.opened)
        assertFalse(vm.state.value.opening)
    }

    @Test
    fun noPreviousAtTheStart() {
        val vm = viewModel(1)
        vm.previous()
        assertTrue(navigator.opened.isEmpty())
    }

    @Test
    fun tapsWhileOpeningAreIgnored() = runTest {
        val gate = CompletableDeferred<Unit>()
        navigator.gate = gate
        val vm = viewModel(3)

        vm.next()
        assertTrue(vm.state.value.opening)
        vm.next()
        vm.previous()
        assertEquals(listOf(4L), navigator.opened)

        gate.complete(Unit)
        assertEquals(FeedSequenceEvent.Open(FeedArticle.Book(4, 40)), vm.events.first())
        assertFalse(vm.state.value.opening)
    }
}

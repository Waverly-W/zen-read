package com.zenread.feature.library

import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShelfSelectionTest {
    private fun book(id: Long, hidden: Boolean = false) = Book(
        id = id, title = "$id", author = "", format = BookFormat.EPUB, filePath = "", coverPath = null,
        fileHash = "$id", lastLocation = null, progress = 0f, createdAt = id, lastReadAt = null, hidden = hidden,
    )

    private val library = (1L..5L).map { book(it) }
    private val secret = book(9, hidden = true)

    private fun TestScope.selector() = ShelfSelector(backgroundScope, onError = {})
    private val ShelfSelector.ids get() = selection.value?.ids

    @Test
    fun `starts with the long-pressed book and toggles`() = runTest {
        val selector = selector()
        selector.toggle(library[0])
        assertNull("nothing is picked before selecting starts", selector.selection.value)

        selector.start(privateShelf = false, first = library[0])
        selector.toggle(library[1])
        assertEquals(setOf(1L, 2L), selector.ids)
        selector.toggle(library[0])
        selector.toggle(library[1])
        assertEquals("dropping the last book does not end selecting", emptySet<Long>(), selector.ids)
        selector.stop()
        assertNull(selector.selection.value)
    }

    @Test
    fun `select all covers what is shown and keeps books picked elsewhere`() {
        val shown = library.take(3)
        val start = ShelfSelection(setOf(2, 5))
        assertFalse(start.hasAll(shown))
        val all = start.toggleAll(shown)
        assertEquals(setOf(1L, 2L, 3L, 5L), all.ids)
        assertTrue(all.hasAll(shown))
        assertEquals(setOf(5L), all.toggleAll(shown).ids)
        assertFalse("an empty folder is not all selected", all.hasAll(emptyList()))
        assertEquals(all, all.toggleAll(emptyList()))
    }

    @Test
    fun `private and public books never mix`() {
        assertEquals(setOf(1L), ShelfSelection(setOf(1)).toggle(secret).toggleAll(listOf(secret)).ids)
        val onPrivateShelf = ShelfSelection(privateShelf = true)
        assertEquals(setOf(9L), onPrivateShelf.toggleAll(library + secret).ids)
    }

    @Test
    fun `books deleted or made private elsewhere drop out`() {
        val picked = ShelfSelection(setOf(1, 2, 3))
        assertSame(picked, picked.prune(library))
        assertEquals(setOf(1L), picked.prune(listOf(book(1), book(2, hidden = true), book(4))).ids)
    }

    @Test
    fun `an action ends selecting, runs once and reports how many books changed`() = runTest {
        val selector = selector()
        val calls = mutableListOf<List<Long>>()
        val gate = CompletableDeferred<Unit>()
        selector.start(privateShelf = false)
        selector.toggleAll(library)
        val action = { selector.run(BulkAction.DELETE, library.drop(1)) { gate.await(); calls += it; it.size } }
        action()
        assertNull(selector.selection.value)
        action() // a second tap finds no selection
        gate.complete(Unit)
        assertEquals(BulkResult(BulkAction.DELETE, 4), selector.results.first())
        runCurrent()
        assertEquals(listOf(listOf(2L, 3L, 4L, 5L)), calls)
    }

    @Test
    fun `an action on books that are all gone does nothing but end selecting`() = runTest {
        val selector = selector()
        var ran = false
        selector.start(privateShelf = false, first = library[0])
        selector.run(BulkAction.MOVE, emptyList()) { ran = true; 1 }
        runCurrent()
        assertFalse(ran)
        assertNull(selector.selection.value)
    }

    @Test
    fun `a failed action is reported`() = runTest {
        val selector = selector()
        selector.start(privateShelf = false, first = library[0])
        selector.run(BulkAction.MOVE, library) { error("disk full") }
        assertEquals(BulkResult(BulkAction.MOVE, null), selector.results.first())
    }
}

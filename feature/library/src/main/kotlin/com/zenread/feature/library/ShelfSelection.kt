package com.zenread.feature.library

import android.util.Log
import androidx.compose.runtime.Immutable
import com.zenread.core.model.Book
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The books picked while selecting on the shelf (docs/shelf-selection.md): ids, from any folder.
 * They are all private ([privateShelf]) or all public.
 */
@Immutable // read-only, never mutated after it is built
internal data class ShelfSelection(val ids: Set<Long> = emptySet(), val privateShelf: Boolean = false) {
    operator fun contains(bookId: Long): Boolean = bookId in ids

    /** Whether every one of [shown] is picked, so 全选 turns into 取消全选. */
    fun hasAll(shown: List<Book>): Boolean = shown.isNotEmpty() && shown.all { it.id in ids }

    fun toggle(book: Book): ShelfSelection = when {
        book.hidden != privateShelf -> this
        book.id in ids -> copy(ids = ids - book.id)
        else -> copy(ids = ids + book.id)
    }

    /** Picks all of [shown], or drops them when all are picked; books picked elsewhere stay. */
    fun toggleAll(shown: List<Book>): ShelfSelection {
        val own = shown.filter { it.hidden == privateShelf }
        val some = own.mapTo(HashSet(own.size)) { it.id }
        return copy(ids = if (hasAll(own)) ids - some else ids + some)
    }

    /** Without the books that are gone from [library], or are now on the other side of the private shelf. */
    fun prune(library: List<Book>): ShelfSelection {
        if (ids.isEmpty()) return this
        val left = library.mapNotNullTo(LinkedHashSet()) { book -> book.id.takeIf { it in ids && book.hidden == privateShelf } }
        return if (left.size == ids.size) this else copy(ids = left)
    }
}

internal enum class BulkAction { MOVE, MAKE_PRIVATE, MAKE_PUBLIC, DELETE }

/** A bulk action that ended: how many books it changed, or null when it failed and changed none. */
internal data class BulkResult(val action: BulkAction, val books: Int?)

/** Holds the selection and runs bulk actions on it. In memory only, like the private shelf being open. */
internal class ShelfSelector(
    /** Outlives the library screen: leaving it must not stop a bulk action. */
    private val scope: CoroutineScope,
    private val onError: (Exception) -> Unit = { Log.w("ShelfSelector", "Bulk action failed", it) },
) {
    private val _selection = MutableStateFlow<ShelfSelection?>(null)

    /** Null when not selecting. */
    val selection: StateFlow<ShelfSelection?> = _selection.asStateFlow()

    private val _results = Channel<BulkResult>(Channel.BUFFERED)
    val results: Flow<BulkResult> = _results.receiveAsFlow()

    fun start(privateShelf: Boolean, first: Book? = null) {
        val empty = ShelfSelection(privateShelf = privateShelf)
        _selection.value = if (first == null) empty else empty.toggle(first)
    }

    fun stop() {
        _selection.value = null
    }

    fun toggle(book: Book) = _selection.update { it?.toggle(book) }

    fun toggleAll(shown: List<Book>) = _selection.update { it?.toggleAll(shown) }

    fun prune(library: List<Book>) = _selection.update { it?.prune(library) }

    /**
     * Ends selecting and runs [write] on the picked books that are still in [library] (null: not
     * known); it returns how many it changed. Nothing happens when no book is left.
     */
    fun run(action: BulkAction, library: List<Book>?, write: suspend (List<Long>) -> Int) {
        val picked = _selection.value ?: return
        val ids = (library?.let(picked::prune) ?: picked).ids.toList()
        stop()
        if (ids.isEmpty()) return
        scope.launch {
            val changed = try {
                write(ids)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
                null
            }
            if (changed != 0) _results.send(BulkResult(action, changed))
        }
    }
}

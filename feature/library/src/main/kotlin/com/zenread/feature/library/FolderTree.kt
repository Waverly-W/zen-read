package com.zenread.feature.library

import com.zenread.core.model.Book
import com.zenread.core.model.BookGroup
import java.text.Collator
import java.util.Locale

/**
 * The shelf folders as a tree. Stored parents can name a folder that no longer exists, or loop
 * after two devices moved folders into each other at the same time; such folders sit at the
 * top level here, so every folder is reachable and nothing is lost.
 */
internal class FolderTree(
    groups: List<BookGroup>,
    collator: Collator = Collator.getInstance(Locale.getDefault()),
) {
    val byId: Map<String, BookGroup> = groups.associateBy { it.id }

    /** Effective parent of every folder (null: top level). */
    private val parents: Map<String, String?> = groups.associate { it.id to effectiveParent(it) }

    private val children: Map<String?, List<BookGroup>> = groups
        .groupBy { parents[it.id] }
        .mapValues { (_, list) ->
            val keys = list.associateWith { collator.getCollationKey(it.name) }
            list.sortedWith(compareBy<BookGroup> { keys.getValue(it) }.thenBy { it.createdAt })
        }

    fun contains(id: String?): Boolean = id != null && id in byId

    fun parentOf(id: String): String? = parents[id]

    /** Folders directly inside [parentId] (null: the top level), by name. */
    fun childrenOf(parentId: String?): List<BookGroup> = children[parentId].orEmpty()

    /** Folders from the top level down to [id], both ends included; empty when [id] is unknown. */
    fun pathTo(id: String?): List<BookGroup> {
        val path = ArrayList<BookGroup>()
        var cursor = id
        while (cursor != null) {
            val group = byId[cursor] ?: break
            path += group
            cursor = parents[cursor]
        }
        return path.asReversed()
    }

    /** [pathTo] as text, "Fiction / Classics"; empty for the top level or an unknown folder. */
    fun pathLabel(id: String?, separator: String = " / "): String = pathTo(id).joinToString(separator) { it.name }

    /** [id] and every folder below it. */
    fun subtree(id: String): Set<String> {
        val out = LinkedHashSet<String>()
        val queue = ArrayDeque(listOf(id))
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (out.add(next)) childrenOf(next).forEach { queue += it.id }
        }
        return out
    }

    /** Every folder, depth-first in display order, with its depth (0 = top level). */
    fun flatten(): List<Pair<BookGroup, Int>> {
        val out = ArrayList<Pair<BookGroup, Int>>(byId.size)
        fun walk(parent: String?, depth: Int) {
            childrenOf(parent).forEach { out += it to depth; walk(it.id, depth + 1) }
        }
        walk(null, 0)
        return out
    }

    /** The folder [book] is in, or null when it is at the top level (or its folder is gone). */
    fun folderOf(book: Book): String? = book.groupId?.takeIf { it in byId }

    private fun effectiveParent(group: BookGroup): String? {
        val parent = group.parentId?.takeIf { it in byId } ?: return null
        // Walk up; reaching [group] again means it is inside a loop.
        val seen = HashSet<String>()
        var cursor: String? = parent
        while (cursor != null && seen.add(cursor)) {
            if (cursor == group.id) return null
            cursor = byId[cursor]?.parentId?.takeIf { it in byId }
        }
        return parent
    }

    companion object {
        val EMPTY = FolderTree(emptyList())
    }
}

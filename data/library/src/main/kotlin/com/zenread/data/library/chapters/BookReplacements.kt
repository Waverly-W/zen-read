package com.zenread.data.library.chapters

import com.zenread.core.database.BookReplacementEntity
import com.zenread.core.database.AnnotationEntity
import com.zenread.core.model.AnnotationType
import com.zenread.data.library.txt.TxtCfiMapper
import com.zenread.data.library.txt.TxtLayout

/** Follows [BookReplacementEntity] rows from a file to the one a book has now. */
class BookReplacements(rows: Iterable<BookReplacementEntity>) {
    private val byOld = rows.associateBy { it.oldHash }

    operator fun get(oldHash: String): BookReplacementEntity? = byOld[oldHash]

    val isEmpty get() = byOld.isEmpty()

    /**
     * The replacements that lead from [hash] to the current file, oldest first. Chapters can go
     * back to an earlier split, so files form circles: a step has to be later than the one before.
     */
    fun path(hash: String): List<BookReplacementEntity> {
        val path = ArrayList<BookReplacementEntity>()
        var current = hash
        var clock = Long.MIN_VALUE
        while (true) {
            val next = byOld[current]?.takeIf { it.updatedAt > clock && it.newHash != current } ?: return path
            path += next
            clock = next.updatedAt
            current = next.newHash
        }
    }

    /** The file that replaced [hash], or [hash] itself. */
    fun current(hash: String): String = path(hash).lastOrNull()?.newHash ?: hash
}

/** Turns positions in the old file of a replacement into positions in the new one. */
class LocationMapper private constructor(private val cfis: TxtCfiMapper) {
    fun point(cfi: String): String? = cfis.point(cfi)

    /**
     * [annotation] in the new file. The first piece keeps its identity, note and tags. A mark that
     * now touches several files becomes one mark per file, with ids that come out the same on every
     * device; a bookmark only marks a place and keeps its first piece. A mark whose CFI cannot be
     * read stays as it is.
     */
    fun annotation(annotation: AnnotationEntity): List<AnnotationEntity> {
        val pieces = cfis.range(annotation.cfi)
        if (pieces.isEmpty()) return listOf(annotation)
        if (annotation.type == AnnotationType.BOOKMARK.name) return listOf(annotation.copy(cfi = pieces.first().cfi))
        val texts = TxtCfiMapper.pieceTexts(annotation.text, pieces)
        return pieces.mapIndexed { i, piece ->
            if (i == 0) {
                annotation.copy(cfi = piece.cfi, text = texts[0])
            } else {
                annotation.copy(
                    id = 0,
                    uuid = TxtCfiMapper.pieceUuid(annotation.uuid, i),
                    cfi = piece.cfi,
                    text = texts[i],
                    note = null,
                    createdAt = annotation.createdAt + i,
                )
            }
        }
    }

    companion object {
        /** Null when the layouts are damaged or belong to different texts. */
        fun of(oldLayout: String, newLayout: String): LocationMapper? {
            val from = TxtLayout.decode(oldLayout) ?: return null
            val to = TxtLayout.decode(newLayout) ?: return null
            return if (from.lineCount == to.lineCount) LocationMapper(TxtCfiMapper(from, to)) else null
        }

        fun of(replacement: BookReplacementEntity) = of(replacement.oldLayout, replacement.newLayout)

        /** The file (0-based) a CFI made by [annotation] or [point] is in. */
        internal fun documentOf(cfi: String): Int? =
            DOCUMENT.find(cfi)?.groupValues?.get(1)?.toIntOrNull()?.let { it / 2 - 1 }

        private val DOCUMENT = Regex("^epubcfi\\(/6/(\\d+)!")
    }
}

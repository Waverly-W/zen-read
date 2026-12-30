package com.zenread.data.ai.comments

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.zenread.core.common.BookMove

/**
 * Moves 书友圈 to the new file of a book whose chapters were redone (docs/txt-chapters.md §4): the
 * switch and its overrides, the circle, and the comments a regeneration would keep. The others
 * were written chapter by chapter for chapters that are gone; they are written again as reading
 * goes on.
 */
internal suspend fun moveComments(db: CommentsDatabase, move: BookMove) = db.useWriterConnection { connection ->
    connection.immediateTransaction {
        val dao = db.dao()
        val old = dao.book(move.oldHash)
        if (old != null) {
            val new = dao.book(move.newHash)
            if (new == null || new.updatedAt <= old.updatedAt) {
                dao.upsertBook(old.copy(fileHash = move.newHash, bookId = move.bookId, updatedAt = old.updatedAt + 1))
            }
            // Off rather than gone: a sync would bring a missing row back switched on.
            if (old.enabled) dao.upsertBook(old.copy(enabled = false, updatedAt = old.updatedAt + 1))
        }
        val cast = dao.cast(move.oldHash)
        val kept = dao.keptComments(move.oldHash).mapNotNull { comment ->
            val cfi = move.mapLocation(comment.paragraphCfi) ?: return@mapNotNull null
            val (oldSection, oldElement) = place(comment.paragraphCfi) ?: return@mapNotNull null
            val (section, element) = place(cfi) ?: return@mapNotNull null
            comment.copy(
                fileHash = move.newHash,
                section = comment.section + section - oldSection,
                paragraph = (comment.paragraph + element - oldElement).coerceAtLeast(0),
                paragraphCfi = cfi,
            )
        }
        dao.resetBook(move.oldHash)
        // The ids stay, so these take the place of the old rows.
        if (kept.isNotEmpty()) dao.insertComments(kept)
        if (cast.isNotEmpty() && dao.cast(move.newHash).isEmpty()) dao.upsertCast(cast.map { it.copy(fileHash = move.newHash) })
    }
}

/** File and element of a CFI in an EPUB made from a TXT. */
private fun place(cfi: String): Pair<Int, Int>? =
    PLACE.find(cfi)?.let { it.groupValues[1].toInt() / 2 to it.groupValues[2].toInt() / 2 }

private val PLACE = Regex("^epubcfi\\(/6/(\\d+)!/4/(\\d+)")

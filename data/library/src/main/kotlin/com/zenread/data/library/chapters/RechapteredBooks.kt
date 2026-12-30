package com.zenread.data.library.chapters

import com.zenread.core.database.ZenReadDatabase
import com.zenread.data.library.txt.TxtLayout
import java.io.File
import java.io.IOException
import javax.inject.Inject

/** Finds the book a file became when its chapters were redone, so importing it again makes no copy. */
class RechapteredBooks @Inject constructor(private val db: ZenReadDatabase, private val moves: BookMoves) {
    /** [restored]: the book's file was missing here and could be made from the imported one. */
    data class Found(val bookId: Long, val restored: Boolean)

    /** The book that now stands for the file with [hash], or null. [file] is that file. */
    suspend fun find(hash: String, file: File): Found? {
        val path = BookReplacements(db.bookReplacementDao().all()).path(hash)
        val last = path.lastOrNull()?.takeIf { it.newHash != hash } ?: return null
        val book = db.bookDao().findByHash(last.newHash) ?: return null
        val target = File(book.filePath)
        if (target.isFile) return Found(book.id, restored = false)
        val layout = TxtLayout.decode(last.newLayout) ?: return Found(book.id, restored = false)
        val temp = moves.tempFile()
        try {
            target.parentFile?.mkdirs()
            val made = BookMoves.write(file, layout, temp) == last.newHash && temp.renameTo(target)
            return Found(book.id, restored = made)
        } catch (_: IOException) {
            return Found(book.id, restored = false)
        } finally {
            temp.delete()
        }
    }
}

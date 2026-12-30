package com.zenread.data.ai.comments

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.zenread.core.common.BookMove
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 书友圈 when a book's chapters are redone (docs/txt-chapters.md). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommentsMoveTest {
    @Test
    fun switchCircleAndLikedCommentsFollow() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), CommentsDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val dao = db.dao()
            dao.upsertBook(BookCommentsEntity("old", bookId = 7, enabled = true, lookahead = 3, updatedAt = 100))
            dao.upsertCast(listOf(CastEntity("old", personaId = 4, regular = true)))
            fun comment(id: String, liked: Boolean) = CommentEntity(
                id = id, fileHash = "old", section = 1, paragraph = 2, paragraphCfi = "epubcfi(/6/4!/4/8/1:0)", start = 0, end = 1,
                sentence = "s", sentenceHash = 1, authorId = 4, nick = "n", level = 1, avatarSeed = 1, text = "t", type = "x",
                likes = 1, liked = liked, fraction = 0.1f, version = 0, createdAt = 1,
            )
            dao.insertComments(listOf(comment("liked", true), comment("other", false)))
            dao.upsertChapter(ChapterStateEntity("old", section = 1, status = ChapterStateEntity.DONE, updatedAt = 1))

            moveComments(db, BookMove(7, "old", "new") { "epubcfi(/6/8!/4/4/1:0)" })

            val book = dao.book("new")!!
            assertTrue(book.enabled)
            assertEquals(3 to 101L, book.lookahead to book.updatedAt)
            assertFalse(dao.book("old")!!.enabled)
            assertEquals(listOf(4), dao.cast("new").map { it.personaId })
            val kept = dao.keptComments("new").single()
            assertEquals(comment("liked", true).copy(fileHash = "new", section = 3, paragraph = 0, paragraphCfi = "epubcfi(/6/8!/4/4/1:0)"), kept)
            assertTrue(dao.generatedComments("old", 1).isEmpty())
            assertTrue(dao.chapters("old").isEmpty() && dao.chapters("new").isEmpty())
        } finally {
            db.close()
        }
    }
}

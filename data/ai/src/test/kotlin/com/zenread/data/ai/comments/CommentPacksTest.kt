package com.zenread.data.ai.comments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentPacksTest {
    private fun chapter(section: Int, version: Int = 0, at: Long = 100, text: String = "好") = PackChapter(
        section = section,
        status = ChapterStateEntity.DONE,
        version = version,
        updatedAt = at,
        comments = listOf(
            PackComment("c$section-$version-$at", 0, "cfi", 0, 3, "句子。", 1, 3, "马甲", 2, 7, text, "comment", 5, fraction = 0.1f, createdAt = at),
        ),
    )

    @Test
    fun packNumbersAndNames() {
        assertEquals(0, CommentPacks.packOf(15))
        assertEquals(1, CommentPacks.packOf(16))
        assertEquals("p1.json", CommentPacks.fileName(1))
        assertEquals(12, CommentPacks.packNumber("p12.json"))
        assertNull(CommentPacks.packNumber("memory.json"))
        assertNull(CommentPacks.packNumber("p1.json.part"))
        assertEquals(16..31, CommentPacks.sections(1).let { it.first..it.last })
    }

    @Test
    fun newerVersionWinsThenFirstGenerated() {
        assertTrue(CommentPacks.compare(chapter(3, version = 1, at = 900), chapter(3, version = 0, at = 100)) > 0)
        assertTrue(CommentPacks.compare(chapter(3, at = 100), chapter(3, at = 900)) > 0)
        assertEquals(0, CommentPacks.compare(chapter(3), chapter(3)))
        // Same version and time, different text: still one winner, the same on both sides.
        val a = chapter(3, text = "甲")
        val b = chapter(3, text = "乙")
        assertEquals(-CommentPacks.compare(a, b), CommentPacks.compare(b, a))
        assertTrue(CommentPacks.compare(a, b) != 0)
    }

    @Test
    fun mergeIsAUnionWithWinners() {
        val local = listOf(chapter(0, at = 100), chapter(2, at = 500))
        val remote = listOf(chapter(1, at = 200), chapter(2, at = 300))
        val merge = CommentPacks.merge(local, remote)
        assertEquals(listOf(0, 1, 2), merge.merged.map { it.section })
        assertEquals(300L, merge.merged[2].updatedAt)
        assertEquals(listOf(1, 2), merge.toImport.map { it.section })
        assertTrue(merge.uploadNeeded(remote))

        val same = CommentPacks.merge(remote, remote)
        assertTrue(same.toImport.isEmpty())
        assertFalse(same.uploadNeeded(remote.reversed()))
        assertTrue(CommentPacks.merge(local, null).uploadNeeded(null))
    }

    @Test
    fun filesRoundTripAndRejectOtherFormats() {
        val file = PackFile(epoch = 2, chapters = listOf(chapter(0)), memory = PackMemory("{}", "前情", 3, false, 9))
        assertEquals(file, CommentPacks.decode(CommentPacks.encode(file)))
        assertNull(CommentPacks.decode("""{"format":"other","epoch":1}""".toByteArray()))
        assertNull(CommentPacks.decode("not json".toByteArray()))
        // Fields a later version adds are skipped.
        val newer = """{"format":"zenread-comments","version":2,"epoch":1,"extra":true,"chapters":[]}"""
        assertEquals(1, CommentPacks.decode(newer.toByteArray())!!.epoch)
    }

    @Test
    fun ownLikeIsNotPartOfTheSharedCount() {
        val entity = CommentEntity(
            id = "x", fileHash = "h", section = 0, paragraph = 0, paragraphCfi = "c", start = 0, end = 1, sentence = "s",
            sentenceHash = 1, authorId = 1, nick = "n", level = 1, avatarSeed = 1, text = "t", type = "comment",
            likes = 8, liked = true, fraction = 0f, version = 0, createdAt = 1,
        )
        assertEquals(7, entity.toPack().likes)
        assertEquals(8, entity.copy(liked = false).toPack().likes)
    }
}

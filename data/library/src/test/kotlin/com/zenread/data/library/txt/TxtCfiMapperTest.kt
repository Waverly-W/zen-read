package com.zenread.data.library.txt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TxtCfiMapperTest {
    private fun layout(text: String) = TxtLayout.decode(text)!!

    /** Ten lines: three before the first chapter, then chapters of four and three (heading included). */
    private val chapters = layout("t3,c4,c3")

    /** The same lines in two numbered parts. */
    private val parts = layout("p5,p5")

    @Test
    fun `layout text round trips`() {
        assertEquals("t3,c4,c3", chapters.encode())
        assertEquals("pzz,v1,cc", layout("pzz,v1,cc").encode())
        for (bad in listOf("", "x3", "t", "t0", "t-1", "t3,", "3")) assertNull(bad, TxtLayout.decode(bad))
        assertEquals(listOf(0, 0, 0, 1, 1, 1, 1, 2, 2, 2), (0..9).map(chapters::documentOf))
    }

    @Test
    fun `points keep their line and offset`() {
        val map = TxtCfiMapper(chapters, parts)
        // Line 0, 3 (a heading), 4 and 9; an added heading takes the first element of a part.
        assertEquals("epubcfi(/6/2!/4/4/1:7)", map.point("epubcfi(/6/2!/4/2/1:7)"))
        assertEquals("epubcfi(/6/2!/4/10/1:0)", map.point("epubcfi(/6/4!/4/2/1:0)"))
        assertEquals("epubcfi(/6/2!/4/12/1:3)", map.point("epubcfi(/6/4!/4/4/1:3)"))
        assertEquals("epubcfi(/6/4!/4/12/1:120)", map.point("epubcfi(/6/6!/4/6/1:120)"))
        // Only the file, or its body.
        assertEquals("epubcfi(/6/2!/4/10/1:0)", map.point("epubcfi(/6/4!)"))
        assertEquals("epubcfi(/6/2!/4/10/1:0)", map.point("epubcfi(/6/4!/4)"))
        for (bad in listOf("", "x", "epubcfi(/6/8!/4/2/1:0)", "epubcfi(/6/4!/6/2)")) assertNull(bad, map.point(bad))
    }

    @Test
    fun `a point in an added heading moves to the text after it`() {
        val map = TxtCfiMapper(parts, chapters)
        assertEquals("epubcfi(/6/2!/4/2/1:0)", map.point("epubcfi(/6/2!/4/2/1:1)"))
        // Between two lines: the next one.
        assertEquals("epubcfi(/6/2!/4/4/1:0)", map.point("epubcfi(/6/2!/4/5:0)"))
        assertEquals("epubcfi(/6/4!/4/6/1:0)", map.point("epubcfi(/6/4!/4/2/1:0)"))
    }

    @Test
    fun `every point comes back`() {
        val there = TxtCfiMapper(chapters, parts)
        val back = TxtCfiMapper(parts, chapters)
        for (line in 0..9) {
            val document = chapters.documentOf(line)
            val cfi = "epubcfi(/6/${2 * document + 2}!/4/${2 * (line - chapters.firstLine(document) + 1)}/1:5)"
            assertEquals(cfi, back.point(there.point(cfi)!!))
            val range = cfi.replace("/1:5)", ",/1:1,/1:5)")
            assertEquals(range, back.range(there.range(range).single().cfi).single().cfi)
        }
    }

    @Test
    fun `ranges inside one file stay whole`() {
        val map = TxtCfiMapper(chapters, parts)
        assertEquals(
            listOf(TxtCfiMapper.Piece("epubcfi(/6/2!/4/4,/1:0,/1:5)", 0, 0)),
            map.range("epubcfi(/6/2!/4/2,/1:0,/1:5)"),
        )
        assertEquals(
            listOf(TxtCfiMapper.Piece("epubcfi(/6/2!/4,/4/1:2,/8/1:6)", 0, 2)),
            map.range("epubcfi(/6/2!/4,/2/1:2,/6/1:6)"),
        )
    }

    @Test
    fun `a range over a new file boundary becomes one piece per file`() {
        val map = TxtCfiMapper(chapters, parts)
        // Lines 3 to 6; the second part starts at line 5.
        val pieces = map.range("epubcfi(/6/4!/4,/2/1:1,/8/1:4)")
        assertEquals(
            listOf(
                TxtCfiMapper.Piece("epubcfi(/6/2!/4,/10/1:1,/13:0)", 3, 4),
                TxtCfiMapper.Piece("epubcfi(/6/4!/4,/4/1:0,/6/1:4)", 5, 6),
            ),
            pieces,
        )
        // The end of a line that was written as the break after it survives another change.
        assertEquals("epubcfi(/6/4!/4,/2/1:1,/5:0)", TxtCfiMapper(parts, chapters).range(pieces[0].cfi).single().cfi)

        assertEquals(listOf("a\nb", "c\nd"), TxtCfiMapper.pieceTexts("a\n\nb\nc\nd", pieces))
        assertEquals("never lose text", listOf("abcd", "abcd"), TxtCfiMapper.pieceTexts("abcd", pieces))
    }

    @Test
    fun `a range in an added heading selects the next line`() {
        val map = TxtCfiMapper(parts, chapters)
        assertEquals("epubcfi(/6/4!/4,/6/1:0,/7:0)", map.range("epubcfi(/6/4!/4/2,/1:0,/1:1)").single().cfi)
        assertEquals("epubcfi(/6/2!/4/2,/1:0,/1:4)", map.range("epubcfi(/6/2!/4,/2/1:0,/4/1:4)").single().cfi)
    }

    @Test
    fun `piece ids are stable`() {
        val uuid = "3b241101-e2bb-4255-8caf-4136c566a962"
        assertEquals(uuid, TxtCfiMapper.pieceUuid(uuid, 0))
        assertEquals(TxtCfiMapper.pieceUuid(uuid, 1), TxtCfiMapper.pieceUuid(uuid, 1))
        assertNotEquals(TxtCfiMapper.pieceUuid(uuid, 1), TxtCfiMapper.pieceUuid(uuid, 2))
    }
}

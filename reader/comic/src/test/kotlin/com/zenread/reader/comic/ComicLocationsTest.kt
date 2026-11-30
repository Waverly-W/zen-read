package com.zenread.reader.comic

import com.zenread.reader.comic.TestVectors.array
import com.zenread.reader.comic.TestVectors.primitive
import com.zenread.reader.comic.TestVectors.string
import com.zenread.reader.comic.TestVectors.strings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComicLocationsTest {
    private val vectors = TestVectors.load("comic-locations.json")

    @Test
    fun encodeMatchesJs() {
        for (case in vectors.array("encode").map { it as JsonObject }) {
            assertEquals(case.string("cfi"), ComicLocations.encode(case.primitive("page").int, case.string("name")))
        }
        assertEquals("epubcfi(/6/12[Vol ^(1^)/a^;b.png])", ComicLocations.encode(5, "Vol (1)/a;b.png"))
    }

    @Test
    fun resolveMatchesJs() {
        val resolve = vectors.getValue("resolve") as JsonObject
        val pages = resolve.getValue("pages").strings()
        val legacy = resolve.getValue("legacy").strings()
        for (case in resolve.array("cases").map { it as JsonObject }) {
            val cfi = case.string("cfi")
            // "throws" in JS (nothing parsable) is page 0 here.
            val expected = case.primitive("expected").intOrNull ?: 0
            val location = ComicLocations.resolve(cfi, pages, legacy)
            assertEquals(cfi, expected, location.page)
            assertEquals(cfi, pages[expected], location.name)
        }
    }

    @Test
    fun encodeOffset() {
        assertEquals("epubcfi(/6/8[Vol 1/004.jpg]@0:37.5)", ComicLocations.encode(3, "Vol 1/004.jpg", 37.5f))
        assertEquals("epubcfi(/6/2[a.jpg]@0:50)", ComicLocations.encode(0, "a.jpg", 50f))
        assertEquals("epubcfi(/6/2[a.jpg]@0:0)", ComicLocations.encode(0, "a.jpg", 0f))
        assertEquals("epubcfi(/6/2[a.jpg]@0:100)", ComicLocations.encode(0, "a.jpg", 250f))
        assertEquals("epubcfi(/6/2[a.jpg]@0:0.0001)", ComicLocations.encode(0, "a.jpg", 0.0001f))
        assertEquals("epubcfi(/6/2[a.jpg])", ComicLocations.encode(0, "a.jpg", Float.NaN))
        assertEquals("epubcfi(/6/8)", ComicLocations.encode(ComicLocation(3)))
        assertEquals("epubcfi(/6/8[x]@0:1.5)", ComicLocations.encode(ComicLocation(3, "x", 1.5f)))
    }

    @Test
    fun parseRoundTrips() {
        val names = listOf("001.jpg", "Vol (1)/a;b.png", "a[1]^b,c=d.jpg", "第1话/01.jpg", "x]y.jpg", "@:/!~.jpg")
        names.forEachIndexed { page, name ->
            assertEquals(ComicLocation(page, name), ComicLocations.parse(ComicLocations.encode(page, name)))
            assertEquals(
                ComicLocation(page, name, 12.25f),
                ComicLocations.parse(ComicLocations.encode(page, name, 12.25f)),
            )
        }
    }

    @Test
    fun parseLegacyAndInvalid() {
        assertEquals(ComicLocation(3), ComicLocations.parse("epubcfi(/6/8)"))
        assertEquals(ComicLocation(3), ComicLocations.parse("epubcfi(/6/8!/4/2:3)"))
        assertEquals(ComicLocation(-1), ComicLocations.parse("epubcfi(/6/0)"))
        assertNull(ComicLocations.parse("epubcfi(/6/7)"))
        assertNull(ComicLocations.parse("garbage"))
        assertNull(ComicLocations.parse(""))
        assertNull(ComicLocations.parse("epubcfi([a.jpg])"))
    }

    @Test
    fun resolveRules() {
        val pages = listOf("001.jpg", "002.JPG", "003.jpg")
        val legacy = listOf("001.jpg", "003.jpg", "__MACOSX/._x.jpg")
        // Named: by name whatever the index; webtoon offset kept.
        assertEquals(ComicLocation(2, "003.jpg", 40f), ComicLocations.resolve("epubcfi(/6/2[003.jpg]@0:40)", pages, legacy))
        // Named but gone: step index, clamped, offset dropped.
        assertEquals(ComicLocation(1, "002.JPG"), ComicLocations.resolve("epubcfi(/6/4[gone.jpg]@0:40)", pages, legacy))
        assertEquals(ComicLocation(2, "003.jpg"), ComicLocations.resolve("epubcfi(/6/80[gone.jpg])", pages, legacy))
        // Legacy: through the old order.
        assertEquals(ComicLocation(2, "003.jpg"), ComicLocations.resolve("epubcfi(/6/4)", pages, legacy))
        // Legacy entry that is no longer a page and nothing after it: clamp.
        assertEquals(ComicLocation(2, "003.jpg"), ComicLocations.resolve("epubcfi(/6/6)", pages, legacy))
        assertEquals(ComicLocation(0, "001.jpg"), ComicLocations.resolve(null, pages, legacy))
        assertEquals(ComicLocation(0, "001.jpg"), ComicLocations.resolve("nonsense", pages, legacy))
        assertEquals(ComicLocation(0, null), ComicLocations.resolve("epubcfi(/6/8)", emptyList(), emptyList()))
    }

    @Test
    fun legacyNameFallsForwardToNextPage() {
        // The old order kept the resource fork and dropped b.JPG (case-sensitive extensions).
        val names = listOf("__MACOSX/._a.jpg", "a.jpg", "c.jpg", "b.JPG")
        val pages = listOf("a.jpg", "b.JPG", "c.jpg")
        val legacy = ComicPageOrder.legacyPageNames(names)
        assertEquals(listOf("__MACOSX/._a.jpg", "a.jpg", "c.jpg"), legacy)
        // Index 0 was the resource fork; the next legacy name that is a page is a.jpg.
        assertEquals(0, ComicLocations.resolve("epubcfi(/6/2)", pages, legacy).page)
        assertEquals(2, ComicLocations.resolve("epubcfi(/6/6)", pages, legacy).page)
    }
}

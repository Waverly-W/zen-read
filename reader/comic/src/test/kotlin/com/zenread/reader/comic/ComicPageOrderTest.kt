package com.zenread.reader.comic

import com.zenread.reader.comic.TestVectors.array
import com.zenread.reader.comic.TestVectors.string
import com.zenread.reader.comic.TestVectors.strings
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** `android.icu` only exists under Robolectric on the JVM. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ComicPageOrderTest {
    private val cases = TestVectors.load("comic-page-order.json").array("cases").map { it as JsonObject }

    @Test
    fun sharedVectors() {
        assertTrue(cases.size >= 10)
        for (case in cases) {
            val names = case.getValue("names").strings()
            assertEquals(case.string("name"), case.getValue("expected").strings(), ComicPageOrder.pageNames(names))
        }
    }

    @Test
    fun sharedLegacyVectors() {
        for (case in cases) {
            val names = case.getValue("names").strings()
            val legacyNames = case["legacyNames"]?.strings() ?: names
            assertEquals(
                case.string("name"),
                case.getValue("legacy").strings(),
                ComicPageOrder.legacyPageNames(names, legacyNames),
            )
        }
    }

    @Test
    fun orderDoesNotDependOnInputOrder() {
        for (case in cases) {
            val names = case.getValue("names").strings()
            assertEquals(ComicPageOrder.pageNames(names), ComicPageOrder.pageNames(names.reversed()))
        }
    }

    @Test
    fun extensionAndJunk() {
        assertEquals(".jpg", ComicPageOrder.extensionOf("a/B.JPG"))
        assertEquals("", ComicPageOrder.extensionOf("a.b/.jpg"))
        assertEquals("", ComicPageOrder.extensionOf("noext"))
        assertTrue(ComicPageOrder.isJunk("__MACOSX/a.jpg"))
        assertTrue(ComicPageOrder.isJunk("a/._b.jpg"))
        assertEquals(false, ComicPageOrder.isJunk("a/b.jpg"))
    }
}

package com.zenread.reader.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Robolectric runs Android's own pull parser (KXmlParser), as on a device. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ComicInfoParserTest {
    @Test
    fun parsesFields() {
        val info = ComicInfoParser.parse(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <ComicInfo xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:xsd="http://www.w3.org/2001/XMLSchema">
              <Title>The Beginning</Title>
              <Series>Blue &amp; Grey</Series>
              <Number>3</Number>
              <Writer>Ann, Bob ; Cy</Writer>
              <Penciller>Dee</Penciller>
              <LanguageISO>ja</LanguageISO>
              <Publisher><![CDATA[Pub <One>]]></Publisher>
              <Summary>  Line one.
            Line two.  </Summary>
              <Genre>Action;Drama</Genre>
              <Manga>YesAndRightToLeft</Manga>
              <Pages>
                <Page Image="0" Type="FrontCover" ImageWidth="800" />
                <Page Image="5" DoublePage="True" />
                <Page Image="6" DoublePage="false" Type="Story"/>
                <Page Image="x" />
              </Pages>
            </ComicInfo>
            """.trimIndent(),
        )!!
        assertEquals("The Beginning", info.title)
        assertEquals("Blue & Grey", info.series)
        assertEquals("3", info.number)
        assertEquals(listOf("Ann", "Bob", "Cy"), info.writers)
        assertEquals(listOf("Dee"), info.pencillers)
        assertEquals("ja", info.language)
        assertEquals("Pub <One>", info.publisher)
        assertEquals("Line one.\nLine two.", info.summary)
        assertEquals(listOf("Action", "Drama"), info.genres)
        assertTrue(info.rightToLeft)
        assertEquals(
            listOf(ComicInfoPage(0, "FrontCover"), ComicInfoPage(5, doublePage = true), ComicInfoPage(6, "Story")),
            info.pages,
        )
        assertEquals("Blue & Grey 3 - The Beginning", info.displayTitle)
        assertEquals(listOf("Ann", "Bob", "Cy"), info.authors)
        assertEquals(0, info.coverPage)
        assertEquals(setOf(5), info.doublePages)
    }

    @Test
    fun firstNonEmptyFieldWinsAndNamesAreCaseInsensitive() {
        val info = ComicInfoParser.parse(
            "<ComicInfo><title> </title><TITLE>B</TITLE><Title>C</Title><Manga>Yes</Manga></ComicInfo>",
        )!!
        assertEquals("B", info.title)
        assertFalse(info.rightToLeft)
        assertEquals(emptyList<ComicInfoPage>(), info.pages)
    }

    @Test
    fun displayTitleRules() {
        assertEquals("S 1", ComicInfo(series = "S", number = "1").displayTitle)
        assertEquals("S", ComicInfo(title = "S", series = "S").displayTitle)
        assertEquals("T", ComicInfo(title = "T").displayTitle)
        assertNull(ComicInfo().displayTitle)
        assertEquals(listOf("P"), ComicInfo(pencillers = listOf("P")).authors)
    }

    @Test
    fun namespacedRootAndBom() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val xml = "<c:ComicInfo xmlns:c=\"urn:x\"><c:Series>漫画</c:Series></c:ComicInfo>".toByteArray()
        assertEquals("漫画", ComicInfoParser.parse(bom + xml)?.series)
        val utf16 = "<?xml version=\"1.0\" encoding=\"UTF-16\"?><ComicInfo><Title>ü</Title></ComicInfo>"
            .toByteArray(Charsets.UTF_16)
        assertEquals("ü", ComicInfoParser.parse(utf16)?.title)
    }

    @Test
    fun rejectsDoctype() {
        val laughs = """
            <?xml version="1.0"?>
            <!DOCTYPE ComicInfo [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;">]>
            <ComicInfo><Title>&b;</Title></ComicInfo>
        """.trimIndent()
        assertNull(ComicInfoParser.parse(laughs))
        assertNull(ComicInfoParser.parse("<!doctype ComicInfo><ComicInfo><Title>x</Title></ComicInfo>"))
        // UTF-16 hides the DOCTYPE from the byte scan; the parser's DOCDECL check still refuses it.
        val utf16 = "<?xml version=\"1.0\" encoding=\"UTF-16\"?><!DOCTYPE ComicInfo><ComicInfo><Title>x</Title></ComicInfo>"
        assertNull(ComicInfoParser.parse(utf16.toByteArray(Charsets.UTF_16)))
    }

    @Test
    fun malformedOrForeignIsNull() {
        assertNull(ComicInfoParser.parse(""))
        assertNull(ComicInfoParser.parse("   "))
        assertNull(ComicInfoParser.parse("not xml"))
        assertNull(ComicInfoParser.parse("<ComicInfo><Title>x</ComicInfo>"))
        assertNull(ComicInfoParser.parse("<ComicInfo><Title>&unknown;</Title></ComicInfo>"))
        assertNull(ComicInfoParser.parse("<package><Title>x</Title></package>"))
        assertNull(ComicInfoParser.parse("<ComicInfo>"))
        assertNull(ComicInfoParser.parse(byteArrayOf(0, 1, 2, -1, -2)))
        assertEquals(ComicInfo(), ComicInfoParser.parse("<ComicInfo/>"))
    }
}

package com.zenread.feature.settings.reading

import com.zenread.core.model.ComicReadingMode
import com.zenread.core.model.ComicTapScheme
import org.junit.Assert.assertEquals
import org.junit.Test

class ComicOptionsTest {
    @Test
    fun `every reading mode is offered once, in enum order`() {
        assertEquals(ComicReadingMode.entries, comicReadingModeOptions.map { it.value })
        assertEquals(comicReadingModeOptions.size, comicReadingModeOptions.map { it.label }.distinct().size)
    }

    @Test
    fun `every tap scheme is offered once with a description`() {
        assertEquals(ComicTapScheme.entries, comicTapSchemeOptions.map { it.value })
        assertEquals(comicTapSchemeOptions.size, comicTapSchemeOptions.map { it.label }.distinct().size)
        val descriptions = comicTapSchemeOptions.map { it.description }
        assertEquals(descriptions.size, descriptions.filterNotNull().distinct().size)
    }
}

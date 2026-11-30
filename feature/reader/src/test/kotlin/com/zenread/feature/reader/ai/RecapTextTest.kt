package com.zenread.feature.reader.ai

import com.zenread.data.ai.prompt.PromptAssembler
import com.zenread.reader.engine.ReaderController.ReadSoFar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecapTextTest {
    @Test
    fun `joins the previous chapter's end with the current chapter`() {
        assertEquals("end of one\n\n…\n\nstart of two", recapText(ReadSoFar("end of one", "start of two")))
        assertEquals("only two", recapText(ReadSoFar("", "only two")))
        assertNull(recapText(ReadSoFar("", " ")))
    }

    @Test
    fun `keeps the most recent text within the prompt budget`() {
        val long = "a".repeat(PromptAssembler.CHAPTER_BUDGET) + "LATEST"
        val text = recapText(ReadSoFar("", long))!!
        assertEquals(PromptAssembler.CHAPTER_BUDGET, text.length)
        assertEquals("LATEST", text.takeLast(6))
    }
}

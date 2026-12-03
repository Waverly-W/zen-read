package com.zenread.feature.reader.comments

import com.zenread.data.ai.comments.ParagraphCount
import com.zenread.reader.engine.CommentBubble
import org.junit.Assert.assertEquals
import org.junit.Test

class BubblesTest {
    @Test
    fun `only busy paragraphs in the top fifth are hot`() {
        val counts = listOf(
            ParagraphCount(0, "a", 12),
            ParagraphCount(1, "b", 6),
            ParagraphCount(2, "c", 1),
            ParagraphCount(3, "d", 2),
            ParagraphCount(4, "e", 1),
            ParagraphCount(5, "", 3),
        )
        assertEquals(
            listOf(
                CommentBubble("a", 12, hot = true),
                CommentBubble("b", 6, hot = true),
                CommentBubble("c", 1, hot = false),
                CommentBubble("d", 2, hot = false),
                CommentBubble("e", 1, hot = false),
            ),
            ReaderCommentsViewModel.bubblesOf(counts),
        )
        assertEquals(emptyList<CommentBubble>(), ReaderCommentsViewModel.bubblesOf(emptyList()))
    }
}

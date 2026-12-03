package com.zenread.feature.settings.ai

import com.zenread.data.ai.comments.GenerationProgress
import com.zenread.data.ai.comments.GenerationStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommentProgressTest {
    private fun at(step: GenerationStep, chapter: Int = 1, chapters: Int = 1, window: Int = 1, windows: Int = 1) =
        GenerationProgress(section = 0, title = "", chapter = chapter, chapters = chapters, step = step, window = window, windows = windows)

    @Test
    fun readingHasNoFraction() {
        assertNull(fractionOf(at(GenerationStep.READING)))
        assertNull(fractionOf(at(GenerationStep.CATCHING_UP)))
    }

    @Test
    fun eachWindowIsTwoCalls() {
        assertEquals(0f, fractionOf(at(GenerationStep.ANALYSING, windows = 2))!!, 1e-6f)
        assertEquals(0.25f, fractionOf(at(GenerationStep.WRITING, windows = 2))!!, 1e-6f)
        assertEquals(0.75f, fractionOf(at(GenerationStep.WRITING, window = 2, windows = 2))!!, 1e-6f)
    }

    @Test
    fun chaptersOfTheRunAddUp() {
        assertEquals(0.5f, fractionOf(at(GenerationStep.ANALYSING, chapter = 2, chapters = 2))!!, 1e-6f)
        assertEquals(5f / 6f, fractionOf(at(GenerationStep.WRITING, chapter = 3, chapters = 3))!!, 1e-6f)
    }
}

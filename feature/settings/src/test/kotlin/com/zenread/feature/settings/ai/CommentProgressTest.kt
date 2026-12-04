package com.zenread.feature.settings.ai

import com.zenread.data.ai.comments.ChapterStateEntity
import com.zenread.data.ai.comments.CommentJob
import com.zenread.data.ai.comments.GenerationProgress
import com.zenread.data.ai.comments.GenerationStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun chaptersShowWhetherTheyAreQueuedOrBeingWritten() {
        val running = CommentJob.Running(at(GenerationStep.WRITING).copy(section = 4), queued = listOf(7))
        assertEquals(ChapterActivity.RUNNING, chapterActivity(running, 4))
        assertEquals(ChapterActivity.QUEUED, chapterActivity(running, 7))
        assertEquals(ChapterActivity.IDLE, chapterActivity(running, 5))
        assertEquals(ChapterActivity.IDLE, chapterActivity(CommentJob.Running(null), 4))
        assertEquals(ChapterActivity.QUEUED, chapterActivity(CommentJob.Queued(listOf(2, 3), retrying = false), 3))
        assertEquals(ChapterActivity.IDLE, chapterActivity(CommentJob.BudgetSpent(1), 3))
    }

    @Test
    fun skippedOrBusyChaptersCannotBeRegenerated() {
        fun chapter(status: String) = ChapterStateEntity("h", 3, status, "第四章", updatedAt = 1)
        assertTrue(canRegenerate(chapter(ChapterStateEntity.DONE), ChapterActivity.IDLE))
        assertTrue(canRegenerate(chapter(ChapterStateEntity.FALLBACK), ChapterActivity.IDLE))
        assertTrue(canRegenerate(chapter(ChapterStateEntity.FAILED), ChapterActivity.IDLE))
        assertFalse(canRegenerate(chapter(ChapterStateEntity.SKIPPED), ChapterActivity.IDLE))
        assertFalse(canRegenerate(chapter(ChapterStateEntity.DONE), ChapterActivity.QUEUED))
        assertFalse(canRegenerate(chapter(ChapterStateEntity.DONE), ChapterActivity.RUNNING))
    }
}

package com.zenread.data.ai.comments

import androidx.work.Data
import androidx.work.WorkInfo
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentWorkTest {
    private fun info(
        state: WorkInfo.State,
        hash: String = "h",
        sections: List<Int> = listOf(0),
        output: Data = Data.EMPTY,
        progress: Data = Data.EMPTY,
        attempts: Int = 0,
    ) = WorkInfo(
        id = UUID.randomUUID(),
        state = state,
        tags = setOf(CommentWork.TAG, CommentWork.bookTag(hash), CommentWork.sectionsTag(sections)),
        outputData = output,
        progress = progress,
        runAttemptCount = attempts,
    )

    @Test
    fun runningWinsAndCarriesProgress() {
        val progress = GenerationProgress(4, "第五章", 2, 3, GenerationStep.WRITING, 2, 2)
        val job = CommentWork.jobOf(
            listOf(
                info(WorkInfo.State.SUCCEEDED, output = CommentWork.succeeded(false, at = 1)),
                info(WorkInfo.State.RUNNING, progress = progress.toData()),
                info(WorkInfo.State.BLOCKED, sections = listOf(6)),
            ),
        )
        assertEquals(CommentJob.Running(progress, queued = listOf(6)), job)
    }

    @Test
    fun queuedJobsMergeTheirSections() {
        val job = CommentWork.jobOf(
            listOf(
                info(WorkInfo.State.ENQUEUED, sections = listOf(3, 4)),
                info(WorkInfo.State.BLOCKED, sections = listOf(4, 5), attempts = 1),
            ),
        )
        assertEquals(CommentJob.Queued(listOf(3, 4, 5), retrying = true), job)
    }

    @Test
    fun theLatestFinishedRunDecides() {
        val failed = info(WorkInfo.State.FAILED, output = CommentWork.failed(FailureReason.AUTH, "HTTP 401", at = 10))
        val ok = info(WorkInfo.State.SUCCEEDED, output = CommentWork.succeeded(false, at = 20))
        assertNull(CommentWork.jobOf(listOf(failed, ok)))
        assertEquals(CommentJob.Failed(FailureReason.AUTH, "HTTP 401", 10), CommentWork.jobOf(listOf(failed)))
        val spent = info(WorkInfo.State.SUCCEEDED, output = CommentWork.succeeded(true, at = 30))
        assertEquals(CommentJob.BudgetSpent(30), CommentWork.jobOf(listOf(failed, ok, spent)))
    }

    @Test
    fun cancelledWorkIsIgnored() {
        assertNull(CommentWork.jobOf(listOf(info(WorkInfo.State.CANCELLED))))
    }

    @Test
    fun jobsAreGroupedByBook() {
        val jobs = CommentWork.jobs(
            listOf(
                info(WorkInfo.State.RUNNING, hash = "a"),
                info(WorkInfo.State.ENQUEUED, hash = "b", sections = listOf(1)),
            ),
        )
        assertEquals(setOf("a", "b"), jobs.keys)
        assertTrue(jobs["a"] is CommentJob.Running)
        assertEquals(CommentJob.Queued(listOf(1), false), jobs["b"])
    }

    @Test
    fun progressRoundTrips() {
        val progress = GenerationProgress(7, "", 1, 1, GenerationStep.CATCHING_UP)
        assertEquals(progress, GenerationProgress.of(progress.toData()))
        assertNull(GenerationProgress.of(Data.EMPTY))
    }
}

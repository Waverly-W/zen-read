package com.zenread.data.ai.comments

import com.zenread.data.ai.comments.BudgetPacer.Plan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BudgetPacerTest {
    @Test
    fun `spreads what is left over the expected chapters`() {
        // 300 limit, 10% reserve: 270 spendable, × 0.9 / 5 chapters = 48.
        assertEquals(Plan.Full(48), BudgetPacer.plan(300, 0, 0, expectedChapters = 5.0))
        assertEquals(Plan.Full(243), BudgetPacer.plan(300, 0, 0, expectedChapters = 0.2))
        assertEquals(Plan.Full(48), BudgetPacer.plan(300, 0, 0, expectedChapters = null))
    }

    @Test
    fun `the reserve keeps a few comments, then it stops`() {
        assertEquals(Plan.Fallback, BudgetPacer.plan(300, 275, 0, expectedChapters = 1.0))
        assertEquals(Plan.Stop, BudgetPacer.plan(300, 298, 0, expectedChapters = 1.0))
        assertEquals(Plan.Stop, BudgetPacer.plan(300, 0, 300L * BudgetPacer.TOKENS_PER_COMMENT_CAP, expectedChapters = 1.0))
        assertEquals(Plan.Stop, BudgetPacer.plan(0, 0, 0, expectedChapters = 1.0))
    }

    @Test
    fun `cached input counts at a quarter against the cap`() {
        assertEquals(1_000L + 250 + 300, BudgetPacer.weightedTokens(input = 2_000, cached = 1_000, output = 300))
        // A provider reporting more cached than total input is clamped.
        assertEquals(500L, BudgetPacer.weightedTokens(input = 2_000, cached = 5_000, output = 0))
        // The fake-server day that stopped at 145 of 300 (167k raw, a third cached) is well under the cap now.
        val weighted = BudgetPacer.weightedTokens(input = 150_000, cached = 50_000, output = 17_000)
        assertEquals(Plan.Full(22), BudgetPacer.plan(300, 145, weighted, expectedChapters = 5.0))
    }

    @Test
    fun `expected chapters come from reading time and chapter length`() {
        assertEquals(4.0, BudgetPacer.expectedChapters(60.0, 30.0, 3_000.0)!!, 1e-9)
        // At least ten minutes are assumed left.
        assertEquals(4.0 / 3, BudgetPacer.expectedChapters(20.0, 50.0, 3_000.0)!!, 1e-9)
        assertNull(BudgetPacer.expectedChapters(null, 0.0, 3_000.0))
    }
}

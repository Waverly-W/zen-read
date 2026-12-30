package com.zenread.feature.library.rechapter

import com.zenread.core.model.ChapterRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PatternProblemTest {
    @Test
    fun `tells why a pattern cannot be a rule`() {
        assertNull(RechapterViewModel.problem("^第.+夜$"))
        assertEquals(PatternProblem.EMPTY, RechapterViewModel.problem(" "))
        assertEquals(PatternProblem.SYNTAX, RechapterViewModel.problem("(第"))
        assertEquals(PatternProblem.TOO_LONG, RechapterViewModel.problem("a".repeat(ChapterRule.MAX_PATTERN + 1)))
    }
}

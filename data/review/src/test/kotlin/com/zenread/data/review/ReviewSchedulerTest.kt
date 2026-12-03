package com.zenread.data.review

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewSchedulerTest {
    private fun candidate(uuid: String, book: Long = 1, color: String = "F6C945", text: String = "text $uuid", tags: Set<String> = emptySet()) =
        ReviewCandidate(uuid, uuid.hashCode().toLong(), book, "Book $book", "Author", "Ch", "cfi", text, null, color, 0, tags)

    private val many = (1..40).map { candidate("u$it") }
    private val day = 20_000L

    /** The full-sort selection [ReviewScheduler.pick] used before the bounded top-K. */
    private fun referencePick(
        candidates: List<ReviewCandidate>,
        states: Map<String, ReviewItemState>,
        today: Long,
        count: Int,
        filter: ReviewFilter = ReviewFilter.ALL,
    ): List<ReviewCandidate> {
        if (count <= 0) return emptyList()
        data class Ranked(val candidate: ReviewCandidate, val rested: Boolean, val key: Double)
        return candidates.asSequence()
            .filter { it.isUsable && filter.matches(it) }
            .distinctBy { it.uuid }
            .mapNotNull { candidate ->
                val state = states[candidate.uuid] ?: ReviewItemState.initial(candidate.uuid)
                if (state.never) return@mapNotNull null
                Ranked(
                    candidate,
                    ReviewScheduler.isRested(state, today),
                    ReviewScheduler.drawKey(today, candidate.uuid, ReviewScheduler.weight(state, today)),
                )
            }
            .sortedWith(compareByDescending<Ranked> { it.rested }.thenByDescending { it.key }.thenBy { it.candidate.uuid })
            .take(count)
            .map { it.candidate }
            .toList()
    }

    @Test
    fun `bounded pick matches a full sort, ties and duplicates included`() {
        val random = java.util.Random(42)
        repeat(200) { round ->
            val size = random.nextInt(60)
            // Duplicated uuids, unusable rows, mixed books, and states with equal keys.
            val pool = (0 until size).map { i ->
                val uuid = "u${random.nextInt(40)}"
                candidate(uuid, book = random.nextInt(3).toLong(), text = if (random.nextInt(10) == 0) " " else "t$i")
            }
            val states = pool.map { it.uuid }.distinct().filter { random.nextBoolean() }.associateWith { uuid ->
                ReviewItemState(
                    uuid,
                    level = random.nextInt(5) - 2,
                    lastShownDay = if (random.nextBoolean()) null else day - random.nextInt(40),
                    never = random.nextInt(8) == 0,
                )
            }
            val filter = if (round % 3 == 0) ReviewFilter(bookId = 1) else ReviewFilter.ALL
            for (count in listOf(0, 1, 3, 5, 15, 100)) {
                assertEquals(
                    referencePick(pool, states, day, count, filter),
                    ReviewScheduler.pick(pool, states, day, count, filter),
                )
            }
        }
    }

    @Test
    fun `same inputs give the same queue`() {
        val a = ReviewScheduler.pick(many, emptyMap(), day, 5)
        val b = ReviewScheduler.pick(many.reversed(), emptyMap(), day, 5)
        assertEquals(5, a.size)
        assertEquals(a, b)
    }

    @Test
    fun `different days give different queues`() {
        val a = ReviewScheduler.pick(many, emptyMap(), day, 5)
        val b = ReviewScheduler.pick(many, emptyMap(), day + 1, 5)
        assertNotEquals(a, b)
    }

    @Test
    fun `never is excluded even when the pool is short`() {
        val states = mapOf("u1" to ReviewItemState("u1", never = true))
        val queue = ReviewScheduler.pick(many.take(3), states, day, 5)
        assertEquals(listOf("u2", "u3"), queue.map { it.uuid }.sorted())
    }

    @Test
    fun `resting highlights come after rested ones and fill a short pool`() {
        val pool = many.take(6)
        // u1..u3 reviewed yesterday (resting 7 days at level 0), u4..u6 never reviewed.
        val states = (1..3).associate { "u$it" to ReviewItemState("u$it", lastShownDay = day - 1) }
        val queue = ReviewScheduler.pick(pool, states, day, 5).map { it.uuid }
        assertEquals(setOf("u4", "u5", "u6"), queue.take(3).toSet())
        assertEquals(5, queue.size)
    }

    @Test
    fun `adding a highlight changes the queue only by that highlight`() {
        val before = ReviewScheduler.pick(many, emptyMap(), day, 5)
        val after = ReviewScheduler.pick(many + candidate("new"), emptyMap(), day, 5)
        val withoutNew = after.filter { it.uuid != "new" }
        assertEquals(before.take(withoutNew.size), withoutNew)
    }

    @Test
    fun `more is drawn more often than less over many days`() {
        val pool = listOf(candidate("a"), candidate("b"))
        // Both equally stale (rested), "a" at +2 (weight 4x), "b" at -2 (1/4x).
        var aFirst = 0
        repeat(2000) { i ->
            val today = day + i
            val states = mapOf(
                "a" to ReviewItemState("a", level = 2, lastShownDay = today - 40),
                "b" to ReviewItemState("b", level = -2, lastShownDay = today - 40),
            )
            if (ReviewScheduler.pick(pool, states, today, 1).single().uuid == "a") aFirst++
        }
        // Expected share 16/17, about 0.94.
        assertTrue("a first $aFirst times", aFirst in 1800..1950)
    }

    @Test
    fun `longer forgotten highlights are drawn more often`() {
        val pool = listOf(candidate("old"), candidate("recent"))
        var oldFirst = 0
        repeat(2000) { i ->
            val today = day + i
            val states = mapOf(
                "old" to ReviewItemState("old", lastShownDay = today - 90),
                "recent" to ReviewItemState("recent", lastShownDay = today - 10),
            )
            if (ReviewScheduler.pick(pool, states, today, 1).single().uuid == "old") oldFirst++
        }
        // Expected share 90/100.
        assertTrue("old first $oldFirst times", oldFirst in 1700..1900)
    }

    @Test
    fun `filters by book, color and tags`() {
        val pool = listOf(
            candidate("a", book = 1, color = "F6C945"),
            candidate("b", book = 2, color = "F6C945", tags = setOf("idea")),
            candidate("c", book = 2, color = "62B0F0", tags = setOf("quote")),
        )
        fun ids(filter: ReviewFilter) = ReviewScheduler.pick(pool, emptyMap(), day, 15, filter).map { it.uuid }.sorted()
        assertEquals(listOf("b", "c"), ids(ReviewFilter(bookId = 2)))
        assertEquals(listOf("a", "b"), ids(ReviewFilter(color = "f6c945")))
        assertEquals(listOf("b"), ids(ReviewFilter(bookId = 2, color = "F6C945")))
        assertEquals(listOf("b", "c"), ids(ReviewFilter(tags = setOf("idea", "quote"))))
    }

    @Test
    fun `empty highlights and duplicates are skipped`() {
        val pool = listOf(candidate("a", text = " "), candidate("b"), candidate("b"))
        assertEquals(listOf("b"), ReviewScheduler.pick(pool, emptyMap(), day, 5).map { it.uuid })
    }

    @Test
    fun `feedback moves the level within bounds and marks the day`() {
        var state = ReviewItemState("a")
        repeat(5) { state = ReviewScheduler.applyFeedback(state, ReviewFeedback.MORE, day) }
        assertEquals(ReviewScheduler.MAX_LEVEL, state.level)
        assertEquals(day, state.lastShownDay)
        assertEquals(5, state.timesShown)
        repeat(9) { state = ReviewScheduler.applyFeedback(state, ReviewFeedback.LESS, day) }
        assertEquals(ReviewScheduler.MIN_LEVEL, state.level)
        state = ReviewScheduler.applyFeedback(state, ReviewFeedback.NEXT, day + 1)
        assertEquals(ReviewScheduler.MIN_LEVEL, state.level)
        assertFalse(state.never)
        assertTrue(ReviewScheduler.applyFeedback(state, ReviewFeedback.NEVER, day).never)
    }

    @Test
    fun `rest period and weight follow the level`() {
        assertEquals(listOf(30, 14, 7, 4, 2), (-2..2).map(ReviewScheduler::restDays))
        val reviewed = ReviewItemState("a", lastShownDay = day - 7)
        assertTrue(ReviewScheduler.isRested(reviewed, day))
        assertFalse(ReviewScheduler.isRested(reviewed, day - 1))
        assertEquals(7.0, ReviewScheduler.weight(reviewed, day), 0.0)
        assertEquals(28.0, ReviewScheduler.weight(reviewed.copy(level = 2), day), 0.0)
        assertEquals(30.0, ReviewScheduler.weight(ReviewItemState("new"), day), 0.0)
        // Reviewed today still has a positive weight.
        assertEquals(1.0, ReviewScheduler.weight(reviewed.copy(lastShownDay = day), day), 0.0)
    }

    @Test
    fun `unit draws stay in range`() {
        repeat(1000) {
            val u = ReviewScheduler.unit(day + it, "uuid-$it")
            assertTrue(u > 0.0 && u <= 1.0)
        }
    }

    @Test
    fun `filter keys`() {
        assertEquals("daily", ReviewFilter.ALL.key)
        assertEquals("book:3|color:F6C945", ReviewFilter(bookId = 3, color = "f6c945").key)
        assertEquals("tags:a,b", ReviewFilter(tags = setOf("b", "a")).key)
    }
}

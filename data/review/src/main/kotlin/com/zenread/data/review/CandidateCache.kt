package com.zenread.data.review

/**
 * The candidates of one open review, kept until highlights change. An answer changes none of them,
 * and reading every highlight again after each card held back the next one.
 */
internal class CandidateCache(private val read: suspend () -> List<ReviewCandidate>) {
    private val lock = Any()
    private var generation = 0
    private var cached: List<ReviewCandidate>? = null

    /** Highlights changed: the next [get] reads them, as does one that is reading right now. */
    fun clear() = synchronized(lock) {
        generation++
        cached = null
    }

    suspend fun get(): List<ReviewCandidate> {
        val (known, startedIn) = synchronized(lock) { cached to generation }
        if (known != null) return known
        val fresh = read()
        synchronized(lock) { if (generation == startedIn) cached = fresh }
        return fresh
    }
}

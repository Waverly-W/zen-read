package com.zenread.feature.feeds.list

/** How long ago an item was published, bucketed for the list (formatted with string resources). */
sealed interface RelativeTime {
    data object JustNow : RelativeTime

    data class Minutes(val count: Int) : RelativeTime

    data class Hours(val count: Int) : RelativeTime

    data class Days(val count: Int) : RelativeTime

    /** A week or more ago: show the date. */
    data class Date(val epochMillis: Long) : RelativeTime

    companion object {
        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE
        private const val DAY = 24 * HOUR

        fun of(epochMillis: Long, now: Long): RelativeTime {
            val age = (now - epochMillis).coerceAtLeast(0)
            return when {
                age < MINUTE -> JustNow
                age < HOUR -> Minutes((age / MINUTE).toInt())
                age < DAY -> Hours((age / HOUR).toInt())
                age < 7 * DAY -> Days((age / DAY).toInt())
                else -> Date(epochMillis)
            }
        }
    }
}

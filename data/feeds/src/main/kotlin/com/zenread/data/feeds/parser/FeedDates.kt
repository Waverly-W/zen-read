// Date parsing adapted from Capy Reader (https://github.com/jocmp/capyreader, GPL-3.0) at
// 7639ad30: capy/src/main/java/com/jocmp/capy/common/TimeHelpers.kt and TimeFormats.kt.
// Changes: returns epoch millis; strips the weekday before parsing (a wrong weekday makes
// java.time reject the whole date); accepts zone-less ISO / "yyyy-MM-dd HH:mm" as UTC;
// future dates are tolerated up to one day instead of none (docs/feeds.md §5.2).
package com.zenread.data.feeds.parser

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.util.Locale

internal object FeedDates {
    /** Dates later than fetch time + this are treated as unknown (Readwise 2026-09 stuck-feed bug). */
    const val FUTURE_TOLERANCE_MILLIS = 24L * 60 * 60 * 1000

    /**
     * [raw] as epoch millis, or [fetchedAt] when it is missing, unparseable or more than a day
     * ahead of [fetchedAt]. The boolean says whether the feed's own date was used.
     */
    fun published(raw: String?, fetchedAt: Long): Pair<Long, Boolean> {
        val parsed = raw?.let(::parse)
        return if (parsed == null || parsed > fetchedAt + FUTURE_TOLERANCE_MILLIS) {
            fetchedAt to false
        } else {
            parsed to true
        }
    }

    fun parse(raw: String): Long? {
        val text = raw.trim().replace(WHITESPACE, " ")
        if (text.isEmpty()) return null
        for (formatter in ISO_ZONED) {
            tryParse { OffsetDateTime.parse(text, formatter).toInstant().toEpochMilli() }?.let { return it }
        }
        for (formatter in LOCAL_DATE_TIMES) {
            tryParse { LocalDateTime.parse(text, formatter).toInstant(ZoneOffset.UTC).toEpochMilli() }?.let { return it }
        }
        // RFC 822 / 1123 and their many mis-spellings. The weekday carries no information and is
        // often wrong, which java.time would reject, so drop it.
        val rfc = text.replace(LEADING_WEEKDAY, "").replace(TRAILING_UT, " GMT")
        for (formatter in RFC_ZONED) {
            tryParse { ZonedDateTime.parse(rfc, formatter).toInstant().toEpochMilli() }?.let { return it }
        }
        for (formatter in RFC_LOCAL) {
            tryParse { LocalDateTime.parse(rfc, formatter).toInstant(ZoneOffset.UTC).toEpochMilli() }?.let { return it }
        }
        for (formatter in DATES) {
            tryParse { LocalDate.parse(text, formatter).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
                ?.let { return it }
        }
        return null
    }

    private inline fun tryParse(block: () -> Long): Long? = try {
        block()
    } catch (_: DateTimeParseException) {
        null
    } catch (_: java.time.DateTimeException) {
        null
    }

    private val WHITESPACE = Regex("\\s+")
    private val LEADING_WEEKDAY = Regex("^[A-Za-z]{2,9}\\.?,?\\s+(?=\\d)")
    private val TRAILING_UT = Regex(" UT$")

    private val ISO_ZONED = listOf(
        DateTimeFormatter.ISO_OFFSET_DATE_TIME,
        // "2024-01-02 03:04:05+08:00", "2024-01-02T03:04:05+0800"
        pattern("yyyy-MM-dd['T'][' ']HH:mm[:ss][.SSSSSSSSS][.SSSSSS][.SSS][XXX][XX][X]"),
    )

    private val LOCAL_DATE_TIMES = listOf(
        DateTimeFormatter.ISO_LOCAL_DATE_TIME,
        pattern("yyyy-MM-dd HH:mm[:ss]"),
        pattern("yyyy/MM/dd HH:mm[:ss]"),
    )

    private val RFC_ZONED = listOf(
        "d MMM yyyy HH:mm[:ss] z",
        "d MMM yyyy HH:mm[:ss] Z",
        "d MMM yyyy HH:mm[:ss] XXX",
        "d MMM yy HH:mm[:ss] z",
        "d MMM yy HH:mm[:ss] Z",
    ).flatMap { listOf(pattern(it, Locale.US), pattern(it, Locale.UK)) }

    private val RFC_LOCAL = listOf("d MMM yyyy HH:mm[:ss]", "d MMM yy HH:mm[:ss]").map { pattern(it, Locale.US) }

    private val DATES = listOf(
        DateTimeFormatter.ISO_LOCAL_DATE,
        pattern("yyyy/MM/dd"),
        pattern("MMM d, yyyy", Locale.US),
        pattern("d MMM yyyy", Locale.US),
    )

    private fun pattern(pattern: String, locale: Locale = Locale.ROOT): DateTimeFormatter =
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(locale)
}

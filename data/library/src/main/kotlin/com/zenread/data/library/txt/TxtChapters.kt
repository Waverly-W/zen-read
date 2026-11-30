package com.zenread.data.library.txt

internal enum class HeadingKind { VOLUME, CHAPTER }

/**
 * Recognises chapter headings on a single cleaned (trimmed) line. A heading must
 * be the whole line, start with the marker and be at most [MAX_LENGTH] chars.
 */
internal object HeadingMatcher {
    const val MAX_LENGTH = 40

    private const val ZH_NUM = "[0-9０-９零〇一二两三四五六七八九十百千万壹贰貳叁參肆伍陆陸柒捌玖拾佰仟]+"
    private const val EN_WORD_NUM = "(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|" +
        "thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|" +
        "sixty|seventy|eighty|ninety|hundred)(?:[- ](?:one|two|three|four|five|six|seven|eight|nine))?"
    private const val EN_NUM = "(?:\\d+|[ivxlcdm]+|$EN_WORD_NUM)"

    /** What may follow a marker before the title text, e.g. `第一章：xxx`. */
    private const val SEPARATOR = "[\\s:：、,，.．·・\\-—–_~～|｜(（\\[【]"

    // Group 1 is whatever follows the marker.
    private val zhChapter = Regex("^(?:正文\\s*)?第\\s*$ZH_NUM\\s*[章回节節话話](.*)$")
    private val zhVolume = Regex("^(?:正文\\s*)?第\\s*$ZH_NUM\\s*[卷部集篇](.*)$")
    private val zhVolumeShort = Regex("^卷\\s*$ZH_NUM(.*)$")
    private val zhSpecial = Regex("^(?:序章|序言|序幕|序|楔子|引子|引言|前言|后记|後記|尾声|尾聲|终章|終章|完本感言)(.*)$")
    private val zhExtra = Regex("^(?:番外|外传|外傳).*$")

    private val enChapter = Regex("^(?:chapter|chap\\.?)\\s+$EN_NUM(?:$|$SEPARATOR.*)", RegexOption.IGNORE_CASE)
    private val enVolume = Regex("^(?:volume|vol\\.|book|part)\\s+$EN_NUM(?:$|$SEPARATOR.*)", RegexOption.IGNORE_CASE)
    private val enSpecial = Regex(
        "^(?:prologue|epilogue|preface|foreword|afterword|interlude)(?:$|$SEPARATOR.*)",
        RegexOption.IGNORE_CASE,
    )

    private val separatorStart = Regex("^$SEPARATOR")
    private val sentencePunctuation = Regex("[，,。！？!?；;]")

    fun match(line: String): HeadingKind? {
        if (line.isEmpty() || line.length > MAX_LENGTH) return null
        // A full stop, or a trailing comma, means body text that happens to start
        // like a heading ("第一节课结束后，他走出教室。").
        if ('。' in line || line.last() in ",，;；、") return null
        zhChapter.matchEntire(line)?.let { return if (validRest(it)) HeadingKind.CHAPTER else null }
        zhVolume.matchEntire(line)?.let { return if (validRest(it)) HeadingKind.VOLUME else null }
        zhVolumeShort.matchEntire(line)?.let { return if (separatedRest(it)) HeadingKind.VOLUME else null }
        zhSpecial.matchEntire(line)?.let { return if (separatedRest(it)) HeadingKind.CHAPTER else null }
        if (zhExtra.matches(line)) return HeadingKind.CHAPTER
        if (looksLikeSentence(line)) return null
        if (enChapter.matches(line) || enSpecial.matches(line)) return HeadingKind.CHAPTER
        if (enVolume.matches(line)) return HeadingKind.VOLUME
        return null
    }

    /** "Part 2 of the plan was simple." — several words ending like a sentence. */
    private fun looksLikeSentence(line: String): Boolean =
        line.last() in ".!?" && line.count { it == ' ' } >= 3

    /** `第一章 标题` and `第一章标题` are fine; `第一节课结束后，…` is not. */
    private fun validRest(match: MatchResult): Boolean {
        val rest = match.groupValues[1]
        if (rest.isEmpty() || separatorStart.containsMatchIn(rest)) return true
        return !sentencePunctuation.containsMatchIn(rest)
    }

    private fun separatedRest(match: MatchResult): Boolean {
        val rest = match.groupValues[1]
        return rest.isEmpty() || separatorStart.containsMatchIn(rest)
    }
}

/** A heading-like line seen while scanning, with the text that follows it. */
internal class HeadingCandidate(
    /** Index among the non-blank lines of the file. */
    val line: Int,
    val kind: HeadingKind,
    val title: String,
) {
    /** Chars of the non-heading lines between this candidate and the next one. */
    var bodyChars: Long = 0
}

internal data class Heading(val line: Int, val title: String, val level: Int, val kind: HeadingKind)

/**
 * Decides which heading candidates become chapters, guarding against false
 * positives:
 *
 * - A run of at least [MIN_TOC_RUN] chapter headings with no text between them is
 *   a table of contents copied into the file. Those lines stay plain text. The
 *   run ends where a title repeats, which is where the real chapters start.
 * - If what is left would make chapters averaging under [MIN_AVERAGE_CHARS]
 *   chars, the matches are noise and the file is treated as having no headings.
 *
 * Volumes are level 1; chapters after the first volume are level 2.
 */
internal object ChapterPlanner {
    const val MIN_TOC_RUN = 3
    const val MIN_AVERAGE_CHARS = 100

    fun plan(candidates: List<HeadingCandidate>, totalChars: Long): List<Heading> {
        val demoted = BooleanArray(candidates.size)
        var i = 0
        while (i < candidates.size) {
            if (candidates[i].bodyChars != 0L || i == candidates.lastIndex) {
                i++
                continue
            }
            val seen = HashSet<String>()
            var j = i
            while (j < candidates.lastIndex && candidates[j].bodyChars == 0L && seen.add(key(candidates[j].title))) j++
            val chapters = (i until j).count { candidates[it].kind == HeadingKind.CHAPTER }
            if (chapters >= MIN_TOC_RUN) for (k in i until j) demoted[k] = true
            i = maxOf(j, i + 1)
        }

        val kept = candidates.filterIndexed { index, _ -> !demoted[index] }
        if (kept.isEmpty()) return emptyList()
        val textChars = totalChars - kept.sumOf { it.title.length.toLong() }
        if (kept.size >= 2 && textChars / kept.size < MIN_AVERAGE_CHARS) return emptyList()

        var inVolume = false
        return kept.map {
            val level = when (it.kind) {
                HeadingKind.VOLUME -> 1.also { inVolume = true }
                HeadingKind.CHAPTER -> if (inVolume) 2 else 1
            }
            Heading(it.line, TxtText.collapseSpaces(it.title), level, it.kind)
        }
    }

    private fun key(title: String) = TxtText.collapseSpaces(title).lowercase()
}

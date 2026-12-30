package com.zenread.data.library.txt

import com.zenread.core.model.ChapterRule

/** Says whether a line is a heading, for the rules a reader can pick (docs/txt-chapters.md §3). */
internal object TxtRules {
    /** Longer lines are never headings, whatever a custom rule says. */
    const val MAX_CUSTOM_LENGTH = 100

    private const val ZH = HeadingMatcher.ZH_NUM
    private const val ZH_LIST = "[〇零一二两三四五六七八九十百千]+"
    private const val REST = "(?:[\\s:：、,，.．·・\\-—–_~～|｜(（\\[【].*)?"

    private val chapter = Regex("^(?:正文\\s*)?第\\s*$ZH\\s*[章回节節话話].*$")
    private val extra = Regex("^(?:序章|序言|序幕|序|楔子|引子|引言|前言|后记|後記|尾声|尾聲|终章|終章|番外|外传|外傳)$REST$")
    private val volume = Regex("^(?:(?:正文\\s*)?第\\s*$ZH\\s*[卷部集篇].*|[卷部]\\s*$ZH$REST)$")

    // "1." "1、" "001 标题" "12" "一、标题" "（三）标题"; not "3.5 元" or "2024年".
    private val number = Regex(
        "^(?:\\d{1,5}(?:\\s*[.．、:：](?!\\d).*|\\s+\\D.*)?|$ZH_LIST(?:[、.．:：].*|\\s+.+)?|[(（](?:\\d{1,4}|$ZH_LIST)[)）].*)$",
    )
    private val bracket = Regex("^【[^【】]+】.{0,20}$")
    private val english = Regex(
        "^(?:(?:chapter|chap\\.?)\\s+${HeadingMatcher.EN_NUM}$REST|(?:prologue|epilogue|preface|foreword|afterword|interlude)$REST)$",
        RegexOption.IGNORE_CASE,
    )
    private val englishVolume = Regex("^(?:volume|vol\\.?|book|part)\\s+${HeadingMatcher.EN_NUM}$REST$", RegexOption.IGNORE_CASE)

    /** Null for [ChapterRule.BySize], which looks at no line. */
    fun matcher(rule: ChapterRule): ((String) -> HeadingKind?)? = when (rule) {
        ChapterRule.Automatic -> HeadingMatcher::match
        ChapterRule.BySize -> null
        ChapterRule.Chapters -> short { if (chapter.matches(it) || extra.matches(it)) HeadingKind.CHAPTER else null }
        ChapterRule.Volumes -> short {
            when {
                volume.matches(it) -> HeadingKind.VOLUME
                chapter.matches(it) || extra.matches(it) -> HeadingKind.CHAPTER
                else -> null
            }
        }
        ChapterRule.Numbers -> short { if (number.matches(it)) HeadingKind.CHAPTER else null }
        ChapterRule.Brackets -> short { if (bracket.matches(it)) HeadingKind.CHAPTER else null }
        ChapterRule.English -> short {
            when {
                english.matches(it) -> HeadingKind.CHAPTER
                englishVolume.matches(it) -> HeadingKind.VOLUME
                else -> null
            }
        }
        is ChapterRule.Custom -> {
            val regex = Regex(rule.pattern);
            { line -> if (line.length <= MAX_CUSTOM_LENGTH && regex.containsMatchIn(line)) HeadingKind.CHAPTER else null }
        }
    }

    /** A heading is short and does not end like a sentence in the middle of the text. */
    private inline fun short(crossinline match: (String) -> HeadingKind?): (String) -> HeadingKind? = { line ->
        if (line.length > HeadingMatcher.MAX_LENGTH || line.last() in "。,，;；") null else match(line)
    }
}

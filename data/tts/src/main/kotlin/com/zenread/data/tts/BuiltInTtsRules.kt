package com.zenread.data.tts

/** A replacement rule that ships with the app. Users can switch it, not edit it. */
data class BuiltInTtsRule(val rule: TtsReplaceRule, val defaultEnabled: Boolean) {
    val id: String get() = rule.id
}

/**
 * Clean-ups most books want: symbols engines read out loud ("波浪号", "星号"), note markers,
 * links and emoji. They run before the user's own rules, in this order. Rules that change
 * meaning or only suit some books are off by default.
 *
 * Every rule leaves digits around symbols alone ("2*3", "3~5"), so numbers keep their sense.
 */
object BuiltInTtsRules {
    private fun rule(id: String, pattern: String, replacement: String = "", defaultEnabled: Boolean = true) =
        BuiltInTtsRule(TtsReplaceRule(id = "$PREFIX$id", pattern = pattern, replacement = replacement, regex = true), defaultEnabled)

    /** 3~5 → 3到5 (Chinese books). Engines otherwise read the tilde, which [TILDE_STAR] keeps between digits. */
    val RANGE_TO = rule("range_to", """(\d)\s*[~～]\s*(?=\d)""", "$1到", defaultEnabled = false)

    /** [1]、［2］、〔3〕、【注4】: footnote markers left as plain text. */
    val NOTE_MARKERS = rule("note_markers", """\[\d{1,3}]|［\d{1,3}］|〔\d{1,3}〕|【注?\d{1,3}】""")

    /**
     * URLs, which engines spell out character by character. Stops at the first CJK character.
     * Not `\b`: Java counts CJK as word characters, so "详见https://" has no boundary.
     */
    val LINKS = rule("links", """(?i)(?<![A-Za-z0-9])(?:https?://|www\.)[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+""")

    /** Emoji, pictographs and the joiners and selectors that build them (★ ♪ ✓ 😂). */
    val EMOJI = rule("emoji", """[\x{1F000}-\x{1FAFF}\x{2600}-\x{27BF}\x{2B00}-\x{2BFF}\x{FE0F}\x{200D}\x{20E3}]+""")

    /** "好啊～", "操**": read as 波浪号 / 星号 by many engines. Kept between digits. */
    val TILDE_STAR = rule("tilde_star", """(?<!\d)[~～*＊]+|[~～*＊]+(?!\d)""")

    /** "！！！" → "！", "？！？" → "？", "。。。" → "。". Leaves …… and —— alone. */
    val REPEATED_PUNCTUATION = rule("repeated_punctuation", """([！!？?])[！!？?]+|([。，,、])\2+""", "$1$2")

    /** Runs of three or more drawing symbols: "-----", "＝＝＝", "###". */
    val SYMBOL_RUNS = rule("symbol_runs", """[-_＿=＝#＃|｜·•]{3,}""")

    /** "（注：……）", "(译注: …)": translator and editor notes in brackets. */
    val BRACKET_NOTES = rule("bracket_notes", """[（(](?:注|译注|编注|按)[:：][^）)]*[）)]""", defaultEnabled = false)

    /** A sentence or paragraph starting with "PS：" or "作者有话说：", to its end. */
    val AUTHOR_NOTES = rule("author_notes", """(?is)^\s*(?:P\.?S\.?|作者有话说|作者的话)\s*[:：].*""", defaultEnabled = false)

    val all: List<BuiltInTtsRule> = listOf(
        RANGE_TO, NOTE_MARKERS, LINKS, EMOJI, TILDE_STAR, REPEATED_PUNCTUATION, SYMBOL_RUNS, BRACKET_NOTES, AUTHOR_NOTES,
    )

    /** Rules the user switched on, given their explicit choices ([states], id → enabled). */
    fun enabled(states: Map<String, Boolean>): List<TtsReplaceRule> =
        all.filter { states[it.id] ?: it.defaultEnabled }.map { it.rule }

    fun isEnabled(rule: BuiltInTtsRule, states: Map<String, Boolean>): Boolean = states[rule.id] ?: rule.defaultEnabled

    const val PREFIX = "builtin:"
}

package com.zenread.core.model

/** How a rule marks the text it matches (docs/highlight-rules.md). */
enum class HighlightRuleMark { TEXT, BACKGROUND, UNDERLINE }

/** Color families; the actual colors depend on whether the page is light or dark. */
enum class HighlightRuleTone { BLUE, TEAL, GREEN, ORANGE, RED, PURPLE, GRAY }

data class HighlightRuleStyle(val mark: HighlightRuleMark, val tone: HighlightRuleTone)

enum class HighlightRuleScope { ALL, BODY, TITLE }

/** A built-in rule: only its switch and style can be changed. */
data class HighlightPreset(val enabled: Boolean, val style: HighlightRuleStyle)

/** A rule the user wrote. */
data class HighlightRule(
    val id: String,
    /** Shown in the list; may be blank. */
    val name: String,
    /** Keywords separated by commas or line breaks, or, with [regex], a JavaScript regular expression. */
    val pattern: String,
    val regex: Boolean = false,
    val style: HighlightRuleStyle = HighlightRuleStyle(HighlightRuleMark.BACKGROUND, HighlightRuleTone.ORANGE),
    val scope: HighlightRuleScope = HighlightRuleScope.ALL,
    val enabled: Boolean = true,
) {
    /** The keywords of a rule that is not a [regex]. */
    val keywords: List<String>
        get() = pattern.split(',', '，', '、', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
}

/** Text the reader styles by itself while reading. Everything is off by default. */
data class HighlightRuleSettings(
    val dialogue: HighlightPreset =
        HighlightPreset(false, HighlightRuleStyle(HighlightRuleMark.TEXT, HighlightRuleTone.GREEN)),
    /** People from the saved glossary (docs/ai-lookup.md). */
    val names: HighlightPreset =
        HighlightPreset(false, HighlightRuleStyle(HighlightRuleMark.TEXT, HighlightRuleTone.BLUE)),
    val authorNotes: HighlightPreset =
        HighlightPreset(false, HighlightRuleStyle(HighlightRuleMark.TEXT, HighlightRuleTone.GRAY)),
    /** The user's rules, at most [MAX_RULES]; where two overlap, the later one is on top. */
    val rules: List<HighlightRule> = emptyList(),
) {
    /** Number of rules switched on, built-in ones included. */
    val enabledCount: Int
        get() = listOf(dialogue, names, authorNotes).count { it.enabled } + rules.count { it.enabled }

    /** Replaces the rule with the same id in place, or adds it; a new rule over [MAX_RULES] is dropped. */
    fun withRule(rule: HighlightRule): HighlightRuleSettings = when {
        rules.any { it.id == rule.id } -> copy(rules = rules.map { if (it.id == rule.id) rule else it })
        rules.size >= MAX_RULES -> this
        else -> copy(rules = rules + rule)
    }

    fun withoutRule(id: String): HighlightRuleSettings = copy(rules = rules.filterNot { it.id == id })

    /** Puts a deleted rule back where it was. */
    fun restored(rule: HighlightRule, index: Int): HighlightRuleSettings =
        if (rules.size >= MAX_RULES || rules.any { it.id == rule.id }) {
            this
        } else {
            copy(rules = rules.toMutableList().apply { add(index.coerceIn(0, size), rule) })
        }

    companion object {
        const val MAX_RULES = 20
    }
}

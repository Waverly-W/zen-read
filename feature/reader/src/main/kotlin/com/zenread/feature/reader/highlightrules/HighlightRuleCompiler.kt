package com.zenread.feature.reader.highlightrules

import com.zenread.core.model.HighlightRule
import com.zenread.core.model.HighlightRuleScope
import com.zenread.core.model.HighlightRuleSettings
import com.zenread.core.model.HighlightRuleStyle
import com.zenread.data.ai.lookup.GlossaryCache
import com.zenread.data.ai.lookup.GlossaryEntry
import com.zenread.data.ai.lookup.GlossaryKind
import com.zenread.data.ai.lookup.SavedGlossary
import com.zenread.reader.engine.HighlightRuleColors
import com.zenread.reader.engine.HighlightRulePatterns
import com.zenread.reader.engine.PageHighlightRule

/** People to highlight, from a glossary built at [boundaryCfi] (reading progress [fraction]). */
data class GlossaryNames(val names: List<String>, val boundaryCfi: String, val fraction: Float) {
    companion object {
        /** From the glossary usable at [position], never one built further on (docs/ai-lookup.md §8). */
        fun choose(saved: List<SavedGlossary>, position: String, fraction: Float): GlossaryNames? =
            GlossaryCache.choose(saved, position, fraction)?.glossary?.let {
                GlossaryNames(of(it.entries), it.boundaryCfi, it.fraction)
            }

        /**
         * The names of the [entries] that are people: alternatives ("宝玉/贾宝玉") and the parts of a
         * translated name ("伊丽莎白·班内特") separately, without remarks in brackets. A single
         * character is left out: it would match inside other words.
         */
        fun of(entries: List<GlossaryEntry>): List<String> = entries
            .filter { it.kind == GlossaryKind.CHARACTER }
            .flatMap { it.name.replace(REMARK, " ").split(ALTERNATIVES) }
            .flatMap { name -> listOf(name) + name.split(*HighlightRulePatterns.NAME_DOTS.toCharArray()) }
            .map { it.trim() }
            .filter { it.codePointCount(0, it.length) in MIN_LENGTH..MAX_LENGTH }
            .distinct()

        private val REMARK = Regex("""[（(\[【][^）)\]】]*[）)\]】]?""")
        private val ALTERNATIVES = Regex("""[/／、,，;；|]""")
        private const val MIN_LENGTH = 2
        private const val MAX_LENGTH = 40
    }
}

/** Why a user's rule cannot run, as far as that shows without the page's regex engine. */
enum class HighlightRuleProblem { EMPTY, TOO_LONG }

/** Turns the settings into the rules the page runs. Pure. */
object HighlightRuleCompiler {
    /** Patterns the names may take up; with the built-in and the user's rules that fills the page's limit. */
    const val MAX_NAME_PATTERNS = PageHighlightRule.MAX_RULES - HighlightRuleSettings.MAX_RULES - 2

    /**
     * Where rules overlap the later one is on top: author's notes, dialogue, names, the user's own.
     * The page also runs them in this order, so a slow regular expression of the user's cannot hold
     * up the built-in rules.
     */
    fun compile(settings: HighlightRuleSettings, names: GlossaryNames?, dark: Boolean): List<PageHighlightRule> = buildList {
        fun css(style: HighlightRuleStyle) = HighlightRuleColors.css(style, dark)
        if (settings.authorNotes.enabled) {
            add(PageHighlightRule(HighlightRulePatterns.AUTHOR_NOTES, css(settings.authorNotes.style), scope = "body"))
        }
        if (settings.dialogue.enabled) {
            add(PageHighlightRule(HighlightRulePatterns.DIALOGUE, css(settings.dialogue.style), scope = "body"))
        }
        if (settings.names.enabled && names != null) {
            HighlightRulePatterns.chunks(names.names, MAX_NAME_PATTERNS).forEach {
                add(PageHighlightRule(it, css(settings.names.style), from = names.boundaryCfi))
            }
        }
        settings.rules.filter { it.enabled && problem(it) == null }.forEach {
            add(PageHighlightRule(pattern(it), css(it.style), scope = it.scope.jsName))
        }
    }

    fun pattern(rule: HighlightRule): String =
        if (rule.regex) rule.pattern else HighlightRulePatterns.words(rule.keywords)

    fun problem(rule: HighlightRule): HighlightRuleProblem? = when {
        if (rule.regex) rule.pattern.isBlank() else rule.keywords.isEmpty() -> HighlightRuleProblem.EMPTY
        pattern(rule).length > HighlightRulePatterns.MAX_LENGTH -> HighlightRuleProblem.TOO_LONG
        else -> null
    }

    private val HighlightRuleScope.jsName: String
        get() = when (this) {
            HighlightRuleScope.ALL -> "all"
            HighlightRuleScope.BODY -> "body"
            HighlightRuleScope.TITLE -> "title"
        }
}

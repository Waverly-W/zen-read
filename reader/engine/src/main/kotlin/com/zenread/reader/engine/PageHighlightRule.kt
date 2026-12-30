package com.zenread.reader.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** One entry of foliate-js `customHighlightRules` (`custom-highlight.js`, at most [MAX_RULES]). */
data class PageHighlightRule(
    /** JavaScript regular expression, flags `gu`. */
    val pattern: String,
    val css: String,
    /** `title` (headings), `body` (everything else) or `all`. */
    val scope: String = "all",
    /**
     * CFI the rule starts at: the page drops every match before it. The names of a glossary built
     * at some position carry that position, so going back can never show them too early, not even
     * until the host has picked an older glossary.
     */
    val from: String? = null,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("pattern", pattern)
        put("scope", scope)
        put("css", css)
        if (from != null) put("from", from)
    }

    companion object {
        const val MAX_RULES = 32
    }
}

/** What [HighlightRulesScript.preview] found in a sample. */
data class HighlightPreview(
    /** UTF-16 ranges of the sample. */
    val matches: List<IntRange>,
    /** The engine's reason for rejecting the pattern. */
    val error: String? = null,
    val timedOut: Boolean = false,
) {
    companion object {
        fun parse(element: JsonElement?, sampleLength: Int): HighlightPreview? {
            val json = element as? JsonObject ?: return null
            val matches = (json["matches"] as? JsonArray).orEmpty().mapNotNull { match ->
                val (start, end) = (match as? JsonArray)?.map { (it as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null }
                    ?.takeIf { it.size == 2 } ?: return@mapNotNull null
                (start until end).takeIf { start in 0 until end && end <= sampleLength }
            }
            return HighlightPreview(
                matches = matches,
                error = (json["error"] as? JsonPrimitive)?.contentOrNull,
                timedOut = (json["timeout"] as? JsonPrimitive)?.booleanOrNull == true,
            )
        }
    }
}

/** Calls into `reader/src/custom-highlight.js`. */
object HighlightRulesScript {
    /**
     * Runs [pattern] over [sample] with the page's own matcher, so the editor accepts and shows
     * exactly what reading will. Null when the page cannot answer.
     */
    suspend fun preview(controller: ReaderController, pattern: String, sample: String): HighlightPreview? = try {
        HighlightPreview.parse(
            controller.evaluateAsync(
                """
                const { previewHighlight } = await import(location.origin + '/reader/src/custom-highlight.js')
                return await previewHighlight(${JsonPrimitive(pattern)}, ${JsonPrimitive(sample)})
                """.trimIndent(),
                timeoutMs = 5_000,
            ),
            sample.length,
        )
    } catch (_: ReaderController.ScriptException) {
        null
    }
}

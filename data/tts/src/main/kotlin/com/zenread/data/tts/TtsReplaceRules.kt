package com.zenread.data.tts

import java.util.regex.Matcher
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
import kotlinx.serialization.Serializable

/**
 * A find-and-replace rule applied to the text before it is spoken: fixing a pronunciation
 * ("曾子" → "增子"), spelling out a symbol, or dropping a recurring line. It never changes the
 * book or the highlight, only what the engine hears.
 */
@Serializable
data class TtsReplaceRule(
    val id: String,
    val pattern: String,
    /** With [regex], `$1` / `${name}` refer to groups and `\$` is a literal dollar sign. */
    val replacement: String = "",
    /** [pattern] is a Java regular expression; otherwise it is matched literally. */
    val regex: Boolean = false,
    val enabled: Boolean = true,
) {
    /** Why [pattern] cannot be used, or null when it can. */
    fun problem(): String? = when {
        pattern.isEmpty() -> "Empty pattern"
        else -> try {
            compile()
            null
        } catch (e: PatternSyntaxException) {
            e.description
        } catch (e: IllegalArgumentException) {
            e.message ?: "Invalid"
        }
    }

    internal fun compile(): Pair<Pattern, String> = if (regex) {
        val pattern = Pattern.compile(pattern)
        // Validate group references now, not on the first match while reading.
        pattern.matcher("").let { probe -> checkReplacement(probe, replacement) }
        pattern to replacement
    } else {
        Pattern.compile(Pattern.quote(pattern)) to Matcher.quoteReplacement(replacement)
    }

    private fun checkReplacement(matcher: Matcher, replacement: String) {
        val compiled = matcher.pattern().pattern()
        // Group numbers beyond the pattern's count or unknown names throw on use.
        val count = matcher.groupCount()
        Regex("""(?<!\\)\$(\d)""").findAll(replacement).forEach {
            require(it.groupValues[1].toInt() <= count) { "No group ${it.groupValues[1]}" }
        }
        require(!replacement.endsWith("\\") || replacement.endsWith("\\\\")) { "Trailing backslash" }
        Regex("""(?<!\\)\$\{(\w+)\}""").findAll(replacement).forEach {
            val name = it.groupValues[1]
            require("(?<$name>" in compiled) { "No group $name" }
        }
    }
}

/** [text] to speak, and where each of its characters came from in the original sentence. */
class RewrittenText internal constructor(
    val text: String,
    /** Source index for each position of [text], plus one for its end; null when unchanged. */
    private val sourceIndex: IntArray?,
) {
    val changed: Boolean get() = sourceIndex != null

    /** Maps an [offset] in [text] (as an engine reports it) back to the original sentence. */
    fun sourceOffset(offset: Int): Int {
        val map = sourceIndex ?: return offset
        return map[offset.coerceIn(0, map.lastIndex)]
    }
}

/**
 * Applies the enabled [TtsReplaceRule]s in order, each to the result of the previous one.
 * Rules that do not compile are skipped. Characters a rule inserts map to the start of the text
 * they replaced, so the page keeps following the right word.
 */
class TtsTextRewriter(rules: List<TtsReplaceRule>) {
    private val compiled: List<Pair<Pattern, String>> = rules
        .filter { it.enabled && it.pattern.isNotEmpty() }
        .mapNotNull { rule -> runCatching { rule.compile() }.getOrNull() }

    val isEmpty: Boolean get() = compiled.isEmpty()

    fun rewrite(text: String): RewrittenText {
        if (compiled.isEmpty() || text.isEmpty()) return RewrittenText(text, null)
        var current = text
        var map = IntArray(text.length + 1) { it }
        var changed = false
        for ((pattern, replacement) in compiled) {
            val matcher = pattern.matcher(current)
            if (!matcher.find()) continue
            val out = StringBuffer(current.length)
            val outMap = IntArrayBuilder(current.length + 1)
            var copied = 0
            try {
                do {
                    val start = matcher.start()
                    val before = out.length
                    matcher.appendReplacement(out, replacement)
                    // appendReplacement copies current[copied, start) and then the replacement.
                    for (i in copied until start) outMap.add(map[i])
                    repeat(out.length - before - (start - copied)) { outMap.add(map[start]) }
                    copied = matcher.end()
                } while (matcher.find())
            } catch (_: RuntimeException) {
                // A group reference the editor's check missed: leave the text to the next rule.
                continue
            }
            matcher.appendTail(out)
            for (i in copied until current.length) outMap.add(map[i])
            outMap.add(map[current.length])
            current = out.toString()
            map = outMap.toArray()
            changed = true
        }
        return if (changed) RewrittenText(current, map) else RewrittenText(text, null)
    }

    companion object {
        val NONE = TtsTextRewriter(emptyList())
    }
}

private class IntArrayBuilder(capacity: Int) {
    private var data = IntArray(capacity.coerceAtLeast(4))
    private var size = 0

    fun add(value: Int) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = value
    }

    fun toArray(): IntArray = data.copyOf(size)
}

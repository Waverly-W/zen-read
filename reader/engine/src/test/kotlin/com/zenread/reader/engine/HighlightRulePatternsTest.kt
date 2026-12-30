package com.zenread.reader.engine

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cases in `highlight-rules.json` also run in JavaScript, with the patterns stored in that file
 * (`node reader/engine/src/test/js/custom-highlight.mjs`); [vectorsHoldTheCurrentPatterns] keeps the
 * two from drifting apart.
 */
class HighlightRulePatternsTest {
    private val vectors = Json.parseToJsonElement(File("src/test/resources/highlight-rules.json").readText()).jsonObject

    private fun find(pattern: String, text: String) = Regex(pattern).findAll(text).map { it.value }.toList()
    private fun JsonElement.strings() = jsonArray.map { it.jsonPrimitive.content }

    private fun check(pattern: String, cases: JsonArray) = cases.forEach { case ->
        val text = case.jsonArray[0].jsonPrimitive.content
        assertEquals(text, case.jsonArray[1].strings(), find(pattern, text))
    }

    @Test
    fun dialogue() = check(HighlightRulePatterns.DIALOGUE, vectors.getValue("dialogue").jsonArray)

    @Test
    fun authorNotes() = check(HighlightRulePatterns.AUTHOR_NOTES, vectors.getValue("authorNotes").jsonArray)

    @Test
    fun words() = vectors.getValue("words").jsonArray.map { it.jsonObject }.forEach { case ->
        val text = case.getValue("text").jsonPrimitive.content
        val pattern = HighlightRulePatterns.words(case.getValue("words").strings())
        assertEquals(text, case.getValue("found").strings(), find(pattern, text))
    }

    @Test
    fun vectorsHoldTheCurrentPatterns() {
        val patterns = vectors.getValue("patterns").jsonObject
        assertEquals(HighlightRulePatterns.DIALOGUE, patterns["dialogue"]?.jsonPrimitive?.content)
        assertEquals(HighlightRulePatterns.AUTHOR_NOTES, patterns["authorNotes"]?.jsonPrimitive?.content)
        val expected = vectors.getValue("words").jsonArray.map { HighlightRulePatterns.words(it.jsonObject.getValue("words").strings()) }
        assertEquals(expected, patterns["words"]?.strings())
    }

    @Test
    fun manyNamesAreSpreadOverPatternsLongestFirst() {
        val chinese = (0 until 300).map { "人物" + ('一' + it) }
        val names = chinese + "欧阳人物甲乙" + (0 until 60).map { "Name${'A' + it % 26}${'a' + it / 26}" }
        val patterns = HighlightRulePatterns.chunks(names, 10)
        assertTrue(patterns.size in 2..10)
        assertTrue(patterns.all { it.length <= HighlightRulePatterns.MAX_LENGTH })
        assertTrue(patterns.first().startsWith("欧阳人物甲乙|"))
        names.forEach { name -> assertTrue(name, patterns.any { find(it, "，$name。") == listOf(name) }) }
        assertEquals(patterns.take(1), HighlightRulePatterns.chunks(names, 1))
    }

    @Test
    fun wordsThatCannotFitAreLeftOut() {
        assertEquals(listOf("甲乙"), HighlightRulePatterns.chunks(listOf("长".repeat(600), "甲乙", " "), 3))
        assertEquals(emptyList<String>(), HighlightRulePatterns.chunks(emptyList(), 3))
    }
}

package com.zenread.reader.engine

import com.zenread.core.model.ReaderSettings
import com.zenread.core.model.ReadingTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PageHighlightRuleTest {
    private fun style(rules: List<PageHighlightRule>) =
        ReaderStyle.build(ReaderSettings(), ReadingTheme.PAPER, "zh-CN", highlightRules = rules)

    @Test
    fun `no rules leave the feature off`() {
        val style = style(emptyList())
        assertEquals(false, style["customHighlightEnabled"]!!.jsonPrimitive.boolean)
        assertEquals(0, style["customHighlightRules"]!!.jsonArray.size)
    }

    @Test
    fun `rules have their own switch and are capped`() {
        val style = style(List(40) { PageHighlightRule("$it", "color:red", scope = "body", from = "epubcfi(/6/2)") })
        assertEquals(true, style["customHighlightEnabled"]!!.jsonPrimitive.boolean)
        // customCSSEnabled would turn off page alignment.
        assertEquals(false, style["customCSSEnabled"]!!.jsonPrimitive.boolean)
        assertEquals(PageHighlightRule.MAX_RULES, style["customHighlightRules"]!!.jsonArray.size)
        assertEquals(
            """{"pattern":"0","scope":"body","css":"color:red","from":"epubcfi(/6/2)"}""",
            style["customHighlightRules"]!!.jsonArray[0].jsonObject.toString(),
        )
        assertNull(PageHighlightRule("a", "").toJson()["from"])
    }

    @Test
    fun `preview results are parsed and checked`() {
        fun parse(json: String) = HighlightPreview.parse(Json.parseToJsonElement(json), sampleLength = 10)
        assertEquals(
            HighlightPreview(listOf(0..1, 8..9)),
            parse("""{"matches":[[0,2],[8,10],[9,11],[3,3],[1]],"error":null,"timeout":false}"""),
        )
        assertEquals(HighlightPreview(emptyList(), error = "Unterminated group"), parse("""{"matches":[],"error":"Unterminated group"}"""))
        assertEquals(HighlightPreview(emptyList(), timedOut = true), parse("""{"matches":[],"timeout":true}"""))
        assertNull(parse("null"))
    }

    @Test
    fun `status events are parsed`() {
        val args = buildJsonArray { add(JsonPrimitive("timeout")) }
        assertEquals(ReaderEvent.HighlightRulesStatus("timeout"), ReaderEvent.parse("onCustomHighlightStatus", args))
        assertNull(ReaderEvent.parse("onCustomHighlightStatus", buildJsonArray { }))
    }
}

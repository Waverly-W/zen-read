package com.zenread.reader.engine

import com.zenread.reader.engine.ReaderEvent.TextRuleProblem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Reports about text rules (docs/text-rules.md). */
class TextRuleEventTest {
    private fun parse(args: String) = ReaderEvent.parse("onTextRuleStatus", Json.parseToJsonElement(args).jsonArray)

    @Test
    fun `reports name the rule and the problem`() {
        assertEquals(TextRuleProblem(TextRuleProblem.Kind.TIMEOUT, "a1"), parse("""[{"status":"timeout","id":"a1"}]"""))
        assertEquals(TextRuleProblem(TextRuleProblem.Kind.LIMITED, null), parse("""[{"status":"limited","id":null}]"""))
        assertNull(parse("""[{"status":"other"}]"""))
        assertNull(parse("[]"))
    }
}

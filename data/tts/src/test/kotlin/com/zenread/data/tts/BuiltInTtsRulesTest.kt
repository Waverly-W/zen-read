package com.zenread.data.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltInTtsRulesTest {
    private fun apply(rule: BuiltInTtsRule, text: String) = TtsTextRewriter(listOf(rule.rule)).rewrite(text).text

    private fun BuiltInTtsRule.assertRewrites(vararg cases: Pair<String, String>) =
        cases.forEach { (input, expected) -> assertEquals("$id: '$input'", expected, apply(this, input)) }

    private fun BuiltInTtsRule.assertKeeps(vararg inputs: String) =
        inputs.forEach { assertEquals("$id: '$it'", it, apply(this, it)) }

    @Test
    fun `every built-in rule compiles, is a regex and has a unique prefixed id`() {
        BuiltInTtsRules.all.forEach {
            assertNull(it.id, it.rule.problem())
            assertTrue(it.rule.regex)
            assertTrue(it.id.startsWith(BuiltInTtsRules.PREFIX))
        }
        assertEquals(BuiltInTtsRules.all.size, BuiltInTtsRules.all.map { it.id }.toSet().size)
    }

    @Test
    fun `defaults and explicit choices decide what is enabled`() {
        val defaults = BuiltInTtsRules.enabled(emptyMap())
        assertTrue(BuiltInTtsRules.LINKS.rule in defaults)
        assertTrue(BuiltInTtsRules.RANGE_TO.rule !in defaults)
        val chosen = BuiltInTtsRules.enabled(mapOf(BuiltInTtsRules.LINKS.id to false, BuiltInTtsRules.RANGE_TO.id to true))
        assertTrue(BuiltInTtsRules.LINKS.rule !in chosen)
        assertTrue(BuiltInTtsRules.RANGE_TO.rule in chosen)
        // Order follows the catalog, not the map.
        assertEquals(BuiltInTtsRules.RANGE_TO.rule, chosen.first())
    }

    @Test
    fun `range to`() {
        BuiltInTtsRules.RANGE_TO.assertRewrites("3~5天" to "3到5天", "10 ～ 20 人" to "10到20 人")
        BuiltInTtsRules.RANGE_TO.assertKeeps("好啊～", "2024-12-15")
    }

    @Test
    fun `note markers`() {
        BuiltInTtsRules.NOTE_MARKERS.assertRewrites(
            "正文[1]。" to "正文。",
            "见［12］和〔3〕" to "见和",
            "此说【注4】可疑【5】" to "此说可疑",
        )
        BuiltInTtsRules.NOTE_MARKERS.assertKeeps("数组 a[i]", "【第一章】", "[1234]")
    }

    @Test
    fun `links`() {
        BuiltInTtsRules.LINKS.assertRewrites(
            "详见https://example.com/a?b=1，然后" to "详见，然后",
            "Visit www.example.org now" to "Visit  now",
            "HTTP://X.COM" to "",
        )
        BuiltInTtsRules.LINKS.assertKeeps("http 协议", "www 是缩写")
    }

    @Test
    fun `emoji`() {
        BuiltInTtsRules.EMOJI.assertRewrites("太好了😂★" to "太好了", "👍🏻赞" to "赞", "心❤️跳" to "心跳")
        BuiltInTtsRules.EMOJI.assertKeeps("《书》「引号」……——", "α + β = γ", "①②")
    }

    @Test
    fun `tilde and star`() {
        BuiltInTtsRules.TILDE_STAR.assertRewrites("好啊～" to "好啊", "可恶**！" to "可恶！", "~开始~" to "开始")
        BuiltInTtsRules.TILDE_STAR.assertKeeps("2*3=6", "3~5天")
    }

    @Test
    fun `repeated punctuation`() {
        BuiltInTtsRules.REPEATED_PUNCTUATION.assertRewrites(
            "什么？！？！" to "什么？",
            "好!!!" to "好!",
            "嗯。。。" to "嗯。",
            "a,,b" to "a,b",
        )
        BuiltInTtsRules.REPEATED_PUNCTUATION.assertKeeps("……", "——", "什么？", "好，好。")
    }

    @Test
    fun `symbol runs`() {
        BuiltInTtsRules.SYMBOL_RUNS.assertRewrites("上文-----下文" to "上文下文", "＝＝＝" to "", "###" to "")
        BuiltInTtsRules.SYMBOL_RUNS.assertKeeps("2024-12-15", "C#", "a--b", "——")
    }

    @Test
    fun `bracket notes`() {
        BuiltInTtsRules.BRACKET_NOTES.assertRewrites(
            "他来了（注：指张三）。" to "他来了。",
            "word (译注: a pun)" to "word ",
        )
        BuiltInTtsRules.BRACKET_NOTES.assertKeeps("（他笑了）", "(see note)")
    }

    @Test
    fun `author notes`() {
        BuiltInTtsRules.AUTHOR_NOTES.assertRewrites(
            "PS：求月票！\n明天加更" to "",
            "  作者有话说: 谢谢" to "",
            "p.s. thanks" to "p.s. thanks", // needs a colon
        )
        BuiltInTtsRules.AUTHOR_NOTES.assertKeeps("他说 PS：不", "作者的话很多")
    }
}

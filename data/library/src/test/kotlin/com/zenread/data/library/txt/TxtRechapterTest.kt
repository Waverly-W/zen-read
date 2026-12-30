package com.zenread.data.library.txt

import com.zenread.core.model.ChapterRule
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading the text back from a converted TXT, and splitting it anew (docs/txt-chapters.md). */
class TxtRechapterTest {
    private val dir: File = Files.createTempDirectory("rechapter").toFile()

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun import(text: String, name: String = "书.txt"): File {
        val out = ByteArrayOutputStream()
        TxtToEpub.convert(name, { ByteArrayInputStream(text.toByteArray()) }, out)
        return File.createTempFile("book", ".epub", dir).apply { writeBytes(out.toByteArray()) }
    }

    private fun lines(file: File): List<String> = TxtEpub.open(file).use { epub ->
        buildList { epub.forEachLine { _, text, _ -> add(text) } }
    }

    private fun plans(file: File, vararg rules: ChapterRule) =
        TxtEpub.open(file).use { TxtRechapter.scan(it, rules.toList()).second }

    private fun split(file: File, rule: ChapterRule): File {
        val plan = plans(file, rule).getValue(rule)
        val out = ByteArrayOutputStream()
        TxtEpub.open(file).use { TxtRechapter.write(it, plan.layout, out) }
        return File.createTempFile("split", ".epub", dir).apply { writeBytes(out.toByteArray()) }
    }

    private fun entry(file: File, name: String) =
        ZipFile(file).use { zip -> zip.getInputStream(zip.getEntry(name)).readBytes().toString(Charsets.UTF_8) }

    private fun paragraph(i: Int) = "\u3000\u3000这是第${i}段“正文” <b> & 'x' 😀，内容足够长，用来让每一章都超过一百个字符，避免被当成误判。".repeat(3)

    private fun novel(heading: (Int) -> String, chapters: Int = 4, body: Int = 5) = buildString {
        appendLine("书名：测试")
        for (c in 1..chapters) {
            appendLine(heading(c))
            repeat(body) { appendLine(paragraph(it)) }
        }
    }

    private val samples = mapOf(
        "chapters" to novel({ "第${it}章   标题  $it" }),
        "volumes" to "第一卷 起\n" + novel({ "第${it}章 a < b & c" }) + "第二卷 终\n" + novel({ "第${it}章" }),
        "no headings, short" to paragraph(1),
        "no headings, long" to (1..200).joinToString("\n") { paragraph(it) },
        "long chapter" to novel({ "第${it}章" }, chapters = 2, body = 400),
        "cut lines" to "第一章\n" + "没有标点的长行".repeat(3000) + "\n第二章\n" + "一句话。".repeat(4000) + "\n第三章 完\n尾",
        "copied contents" to "第一章 甲\n第二章 乙\n第三章 丙\n" + novel({ "第${it}章" }),
        "noise" to (1..30).joinToString("\n") { "第${it}章\n短" },
        "surrogates at the cut" to "第一章\n" + "😀".repeat(9000),
    )

    @Test
    fun `the same text comes back and 自动 writes the import again, byte for byte`() {
        for ((name, text) in samples) {
            val file = import(text)
            assertTrue(name, TxtEpub.isOurs(file))
            val automatic = plans(file, ChapterRule.Automatic).getValue(ChapterRule.Automatic)
            assertTrue("$name: 自动 is what the book has", automatic.isCurrent)
            assertArrayEquals(name, file.readBytes(), split(file, ChapterRule.Automatic).readBytes())
        }
    }

    @Test
    fun `going back to 自动 from any other rule gives the imported file`() {
        for ((name, text) in samples) {
            val file = import(text)
            for (rule in listOf(ChapterRule.BySize, ChapterRule.Custom("1", "", "^这|短|章"))) {
                if (plans(file, rule)[rule] == null) continue
                val other = split(file, rule)
                assertTrue("$name $rule", TxtEpub.isOurs(other))
                assertEquals("$name $rule: same text", lines(file), lines(other))
                assertArrayEquals("$name $rule", file.readBytes(), split(other, ChapterRule.Automatic).readBytes())
                // And split the same way again it is the same file: other devices build it themselves.
                assertArrayEquals("$name $rule twice", other.readBytes(), split(other, rule).readBytes())
            }
        }
    }

    @Test
    fun `text that escapes comes back as it was`() {
        val line = "a & b < c > d \"e\" 'f' &amp; 😀\ttab"
        assertEquals(listOf(line, "第二行"), lines(import("$line\r\n\r\n第二行")))
        assertNull(TxtEpub.unescape("&nbsp;"))
        assertNull(TxtEpub.unescape("a<b"))
    }

    @Test
    fun `each preset finds its headings`() {
        val headings = mapOf<ChapterRule, (Int) -> String>(
            ChapterRule.Chapters to { "第${it}章 标题" },
            ChapterRule.Numbers to { listOf("$it.", "00$it 标题", "一、标题", "$it、标题")[it - 1] },
            ChapterRule.Brackets to { "【标题$it】" },
            ChapterRule.English to { "Chapter $it: Title" },
        )
        for ((rule, heading) in headings) {
            val plan = plans(import(novel(heading)), rule).getValue(rule)
            assertEquals("$rule", (1..4).map(heading), plan.chapters.mapNotNull { it.title })
            assertEquals("text before the first chapter", null, plan.chapters.first().title)
            assertEquals(5L, plan.chapters.first().chars)
        }
        val volumes = import("第一部 起\n" + novel({ "第${it}章" }))
        val plan = plans(volumes, ChapterRule.Volumes).getValue(ChapterRule.Volumes)
        assertEquals(listOf(1, 2, 2, 2, 2), plan.chapters.filter { it.title != null }.map { it.level })
        assertEquals(5, plan.count)
    }

    @Test
    fun `sentences are not numbered headings`() {
        val match = TxtRules.matcher(ChapterRule.Numbers)!!
        for (line in listOf("3.5 元一斤", "2024年的春天", "一个人走了", "1. 他说完就走了。", "十分钟后他回来")) {
            assertNull(line, match(line))
        }
        for (line in listOf("1", "12.", "1. 开始", "003 归来", "十二、重逢", "（三）", "二 出发")) {
            assertEquals(line, HeadingKind.CHAPTER, match(line))
        }
    }

    @Test
    fun `numbers and parts are told apart after a rule`() {
        // Real lines that read like the parts an import adds.
        val file = import((1..3).joinToString("\n") { "$it\n${paragraph(it)}" })
        val split = split(file, ChapterRule.Numbers)
        assertEquals(lines(file), lines(split))
        assertTrue("<h2>1</h2>" in entry(split, "OEBPS/text/00001.xhtml"))
        assertArrayEquals(file.readBytes(), split(split, ChapterRule.Automatic).readBytes())
    }

    @Test
    fun `other EPUBs are refused`() {
        val file = import(samples.getValue("chapters"))
        fun changed(name: String, change: (String) -> String): File {
            val copy = File.createTempFile("changed", ".epub", dir)
            ZipFile(file).use { zip ->
                ZipOutputStream(copy.outputStream()).use { out ->
                    for (entry in zip.entries()) {
                        out.putNextEntry(ZipEntry(entry.name))
                        val bytes = zip.getInputStream(entry).readBytes()
                        out.write(if (entry.name == name) change(bytes.toString(Charsets.UTF_8)).toByteArray() else bytes)
                        out.closeEntry()
                    }
                }
            }
            return copy
        }
        val opf = "OEBPS/content.opf"
        assertTrue(TxtEpub.isOurs(changed(opf) { it }))
        // What a saved web article has and a TXT has not.
        assertFalse(TxtEpub.isOurs(changed(opf) { it.replace("<dc:language>", "<dc:source>https://example.com/</dc:source>\n<dc:language>") }))
        assertFalse(TxtEpub.isOurs(changed(opf) { it.replace("-5", "-4") }))
        assertFalse(TxtEpub.isOurs(changed("OEBPS/style.css") { "p { color: red }" }))
        assertFalse(TxtEpub.isOurs(File(dir, "text").apply { writeText("not a zip") }))
        val broken = changed("OEBPS/text/00002.xhtml") { it.replaceFirst("<p>", "<p class=\"x\">") }
        assertTrue(runCatching { lines(broken) }.exceptionOrNull() is NotTxtEpubException)
    }

    @Test
    fun `custom rules are found, checked and stopped`() = runBlocking {
        val file = import(novel({ "== $it ==" }))
        val found = CustomRuleScan.run(file, ChapterRule.Custom("a", "", "^== \\d+ ==$")) as CustomScanResult.Found
        assertEquals(4, found.plan.count)
        assertEquals(CustomScanResult.Nothing, CustomRuleScan.run(file, ChapterRule.Custom("b", "", "^nothing$")))
        assertEquals(CustomScanResult.Invalid, CustomRuleScan.run(file, ChapterRule.Custom("c", "", "(")))
        val slow = import("a".repeat(60) + "!\n正文")
        assertEquals(CustomScanResult.TooSlow, CustomRuleScan.run(slow, ChapterRule.Custom("d", "", "^(a|aa)+(b)\\2$")))
    }

    @Test
    fun `chapter titles belong to files`() {
        val file = import(samples.getValue("long chapter"))
        TxtEpub.open(file).use { epub ->
            val layout = epub.forEachLine { _, _, _ -> }
            val titles = TxtRechapter.chapterTitles(epub, layout)
            assertEquals(layout.documents.size, titles.size)
            assertEquals("", titles.first())
            assertEquals(setOf("", "第1章", "第2章"), titles.toSet())
        }
    }
}

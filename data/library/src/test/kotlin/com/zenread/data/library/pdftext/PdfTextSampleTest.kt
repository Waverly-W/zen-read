package com.zenread.data.library.pdftext

import com.zenread.data.library.export.EpubAssembler
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A PDF printed by Chrome, as `pdf-text.js` read it (`src/test/js/pdf-text.mjs --write`), all the
 * way to an EPUB. The EPUB and its places are left in `build/pdftext` for that script to open.
 */
class PdfTextSampleTest {
    private val lines = javaClass.getResource("/pdftext/sample.jsonl")!!.readText().trim().lines().map { Json.parseToJsonElement(it).jsonObject }
    private val pages = lines.drop(1).mapIndexed { i, json -> PdfTextConverter.page(i, json) }
    private val blocks = PdfTextLayout.blocks { pages.asSequence() }

    @Test
    fun textComesOutWhole() {
        val text = blocks.filter { it.kind == BlockKind.PARAGRAPH }.map { it.text }
        val alpha = text.single { it.startsWith("alpha0 ") }
        assertEquals((0 until 260).joinToString(" ") { "alpha$it text" } + " end of alpha.", alpha)
        assertTrue(text.any { it.startsWith("beta0 ") && it.endsWith("end of beta.") })
        val zh = text.filter { it.startsWith("这一段中文") }
        assertEquals(4, zh.size)
        assertTrue(zh.none { ' ' in it } && zh.toSet().size == 1)
        // Two columns: all of the first paragraph, then all of the second.
        assertEquals((0 until 150).joinToString(" ") { "left$it text" }, text.single { it.startsWith("left0 ") })
        assertTrue(text.single { it.startsWith("right0 ") }.endsWith("right149 text end of columns."))
        assertFalse(blocks.any { "Running Header" in it.text || Regex("\\d+").matches(it.text) })
        assertEquals(
            listOf("Chapter One", "Smaller heading", "第二章 中文", "Chapter Three"),
            blocks.filter { it.kind == BlockKind.HEADING }.map { it.text },
        )
        assertEquals(1, blocks.count { it.kind == BlockKind.PICTURE })
    }

    @Test
    fun becomesAnEpub() = runTest {
        val plan = PdfTextPlan.of(blocks, PdfTextConverter.outline(lines[0])) { _, _ -> "" }
        assertEquals(listOf(1, 2, 1, 1), plan.toc.map { it.level })
        assertEquals(3, plan.documents.size)
        val folder = File("build/pdftext").apply { mkdirs() }
        val file = File(folder, "sample.epub")
        val map = file.outputStream().use { out ->
            PdfTextEpub(EpubAssembler(out, "Sample", null, "en", "urn:x"), "cafe", pages.size, "Sample", "en").write(blocks, plan) { JPEG }
        }
        val places = blocks.filter { it.kind != BlockKind.PICTURE }.flatMap { block -> block.starts.map { block.text.substring(it.offset).take(12) to it.page } }
            .distinctBy { it.second }
        for ((_, page) in places) assertEquals(page, map.pageFor(map.cfiFor(page)!!))
        File(folder, "sample.epub.json").writeText(
            JsonArray(places.map { (text, page) -> JsonObject(mapOf("cfi" to JsonPrimitive(map.cfiFor(page)), "starts" to JsonPrimitive(text.trim()))) }).toString(),
        )
    }

    private companion object {
        /** Not a picture, but nothing here looks at it. */
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
    }
}

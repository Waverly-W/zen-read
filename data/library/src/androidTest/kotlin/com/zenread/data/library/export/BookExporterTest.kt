package com.zenread.data.library.export

import android.net.Uri
import android.util.Log
import android.util.Xml
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import com.zenread.reader.engine.BookFileRegistry
import com.zenread.reader.engine.HeadlessBook
import com.zenread.reader.engine.ReaderWebViewFactory
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

/** Converts books with foliate-js in a real offscreen WebView (docs/book-export.md §5). */
@RunWith(AndroidJUnit4::class)
class BookExporterTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val exporter = BookFileRegistry().let { files ->
        BookExporter(context, HeadlessBook(context, ReaderWebViewFactory(files), files), Dispatchers.IO)
    }

    @Test
    fun fb2BecomesAnEpubWithItsPicturesLinksAndContents() = runBlocking {
        val book = book(File(context.cacheDir, "sample.fb2").apply { writeText(FB2) }, BookFormat.FB2)
        val out = File(context.cacheDir, "sample.epub")
        exporter.export(book, ExportFormat.EPUB, Uri.fromFile(out))

        val entries = ZipFile(out).use { zip -> zip.entries().toList().associate { it.name to zip.getInputStream(it).readBytes() } }
        val docs = entries.filterKeys { it.startsWith("OEBPS/text/") }.mapValues { it.value.decodeToString() }
        assertTrue(docs.size >= 2)
        docs.forEach { (name, text) -> assertWellFormed(name, text) }
        assertFalse(docs.values.any { "blob:" in it })
        assertTrue("the picture is a file of the EPUB", entries.keys.any { it.startsWith("OEBPS/res/") && it.endsWith(".png") })
        assertTrue("the link to chapter 2 names its anchor", docs.values.any { Regex("href=\"\\d{5}\\.xhtml#ch2\"").containsMatchIn(it) })
        val nav = entries.getValue("OEBPS/nav.xhtml").decodeToString()
        assertTrue(nav, "第一章" in nav && "第二章" in nav)
        val opf = entries.getValue("OEBPS/content.opf").decodeToString()
        assertTrue(opf, "<dc:language>zh</dc:language>" in opf)
    }

    @Test
    fun fb2BecomesText() = runBlocking {
        val book = book(File(context.cacheDir, "sample.fb2").apply { writeText(FB2) }, BookFormat.FB2)
        val out = File(context.cacheDir, "sample.txt")
        exporter.export(book, ExportFormat.TXT, Uri.fromFile(out))
        val text = out.readText()
        assertTrue(text, text.startsWith("测试之书\n张三\n\n"))
        assertTrue(text, "第一段" in text && "第二段" in text && "注释。" in text)
    }

    /**
     * Real books, when there are any: push them to the test app's external files under
     * `samples/` (see docs/book-export.md §5); results are written next to them under `out/`.
     */
    @Test
    fun localSamples() = runBlocking {
        val samples = context.getExternalFilesDir("samples")?.listFiles().orEmpty()
            .filter { BookFormat.fromFileName(it.name) != null }
        assumeTrue("no samples", samples.isNotEmpty())
        val outDir = context.getExternalFilesDir("out")!!
        for (sample in samples) {
            val format = BookFormat.fromFileName(sample.name)!!
            val book = book(sample, format)
            for (target in BookExports.formatsFor(format) - ExportFormat.ORIGINAL) {
                val out = File(outDir, sample.nameWithoutExtension + "." + target.name.lowercase())
                val start = System.currentTimeMillis()
                exporter.export(book, target, Uri.fromFile(out))
                Log.i(TAG, "${sample.name} → $target: ${out.length()} bytes in ${System.currentTimeMillis() - start} ms")
                if (target == ExportFormat.EPUB) {
                    ZipFile(out).use { zip ->
                        val entries = zip.entries().toList()
                        assertEquals("mimetype", entries.first().name)
                        for (entry in entries.filter { it.name.startsWith("OEBPS/text/") }) {
                            val text = zip.getInputStream(entry).readBytes().decodeToString()
                            assertWellFormed("${sample.name}:${entry.name}", text)
                            assertFalse("${sample.name}:${entry.name} keeps a blob: URL", "blob:" in text)
                        }
                    }
                    // The reader opens the result: its text comes back out.
                    val again = File(outDir, sample.nameWithoutExtension + ".epub.txt")
                    exporter.export(book(out, BookFormat.EPUB), ExportFormat.TXT, Uri.fromFile(again))
                    assertTrue(again.length() > out.length() / 20)
                } else {
                    assertTrue(out.length() > 100)
                }
            }
        }
    }

    private fun assertWellFormed(name: String, xml: String) {
        val parser = Xml.newPullParser()
        parser.setInput(xml.reader())
        try {
            while (parser.next() != XmlPullParser.END_DOCUMENT) Unit
        } catch (e: Exception) {
            throw AssertionError("$name is not well-formed: ${e.message}\n${xml.take(2000)}", e)
        }
    }

    private fun book(file: File, format: BookFormat) = Book(
        id = 1,
        title = if (format == BookFormat.FB2 && file.name == "sample.fb2") "测试之书" else file.nameWithoutExtension,
        author = if (file.name == "sample.fb2") "张三" else "",
        format = format,
        filePath = file.path,
        coverPath = null,
        fileHash = file.name,
        lastLocation = null,
        progress = 0f,
        createdAt = 0,
        lastReadAt = null,
    )

    private companion object {
        const val TAG = "BookExporterTest"
        const val PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg=="
        val FB2 = """
            <?xml version="1.0" encoding="utf-8"?>
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
            <description><title-info><book-title>测试之书</book-title>
            <author><first-name>张</first-name><last-name>三</last-name></author><lang>zh</lang></title-info></description>
            <body>
            <section><title><p>第一章</p></title><p>第一段。<a l:href="#n1" type="note">[1]</a></p>
            <image l:href="#img1"/><p>跳到<a l:href="#ch2">第二章</a></p></section>
            <section id="ch2"><title><p>第二章</p></title><p>第二段。</p></section>
            </body>
            <body name="notes"><section id="n1"><title><p>1</p></title><p>注释。</p></section></body>
            <binary id="img1" content-type="image/png">$PNG</binary>
            </FictionBook>
        """.trimIndent()
    }
}

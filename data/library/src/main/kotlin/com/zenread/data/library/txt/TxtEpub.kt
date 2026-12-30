package com.zenread.data.library.txt

import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** The file is not an EPUB this app made from a TXT, or not in the form it writes them. */
internal class NotTxtEpubException(message: String) : IOException(message)

/**
 * Reads the lines of a TXT back from the EPUB made of it (docs/txt-chapters.md §2). The TXT itself
 * is not kept, but every non-blank line of it is one element there.
 *
 * Only our own files are accepted: the package document has to be, byte for byte, what
 * [TxtEpubWriter] writes for this title and number of files. Web articles and exported books carry
 * more in theirs, and other people's EPUBs look nothing like it.
 */
internal class TxtEpub private constructor(private val zip: ZipFile, private val info: Info) : Closeable {
    private class Info(
        val title: String,
        val author: String?,
        val language: String,
        val identifier: String,
        val documents: Int,
        val note: Note?,
    )

    /** What a book split by another rule than 自动 says about itself; it cannot be told from the text. */
    private class Note(val layout: TxtLayout, val continued: Set<Int>)

    val title get() = info.title
    val author get() = info.author
    val language get() = info.language
    val identifier get() = info.identifier

    /** Split by the rules of the import: the file is what importing the TXT gives. */
    val isAutomatic get() = info.note == null

    fun interface LineAction {
        /** [continued]: the rest of a line that was cut for its length; never a heading. */
        fun line(index: Int, text: String, continued: Boolean)
    }

    /** Calls [action] for every line in order and returns how the lines are spread over the files. */
    fun forEachLine(action: LineAction): TxtLayout {
        val synthetic = info.note == null && hasAddedHeadings()
        val documents = ArrayList<TxtLayout.Document>(info.documents)
        var index = 0
        var previous = 0
        var chapterTitle = title
        for (n in 1..info.documents) {
            val first = index
            var start = DocStart.PLAIN
            fun line(text: String, paragraph: Boolean) {
                val continued = paragraph && (info.note?.continued?.contains(index) ?: isContinuation(previous, text.length))
                action.line(index++, text, continued)
                previous = text.length
            }
            reader(n).use { reader ->
                val body = Body(reader, n)
                body.heading?.let { (tag, text) ->
                    start = when {
                        info.note != null -> info.note.layout.documents[n - 1].start
                        synthetic -> DocStart.PART
                        tag == "h1" -> DocStart.VOLUME
                        else -> DocStart.CHAPTER
                    }
                    if ((tag == "h1") != (start == DocStart.VOLUME) || start == DocStart.PLAIN) damaged(n)
                    if (start != DocStart.PART) {
                        chapterTitle = TxtText.collapseSpaces(text)
                        line(text, paragraph = false)
                    } else {
                        chapterTitle = text
                    }
                }
                body.checkTitle(chapterTitle, language)
                body.forEachParagraph { line(it, paragraph = true) }
            }
            if (index == first) damaged(n)
            documents += TxtLayout.Document(start, index - first)
        }
        val layout = TxtLayout(documents)
        if (info.note != null && info.note.layout != layout) throw NotTxtEpubException("The note does not fit the text")
        return layout
    }

    /**
     * Whether the headings are numbers (or, in a single file, the book's title) that the import
     * added to a text without chapters. A title that reads like a chapter heading was found in the
     * text: with a heading of that wording the import would have used it.
     */
    private fun hasAddedHeadings(): Boolean {
        fun heading(n: Int) = reader(n).use { Body(it, n).heading }?.takeIf { it.first == "h2" }?.second
        if (info.documents == 1) return heading(1) == title && HeadingMatcher.match(title) != HeadingKind.CHAPTER
        // 自动 never takes a bare number for a heading, so the first file is enough.
        return heading(1) == "1"
    }

    /** [TxtLineReader] cuts lines at 4096 chars: the pieces before and after make up at least that. */
    private fun isContinuation(previous: Int, length: Int) =
        previous in TxtLineReader.MAX_PIECE / 2 - TRIMMED..TxtLineReader.MAX_PIECE &&
            previous + length >= TxtLineReader.MAX_PIECE - TRIMMED

    private fun reader(n: Int): BufferedReader {
        val entry = zip.getEntry("OEBPS/" + TxtEpubWriter.href(n)) ?: damaged(n)
        return zip.getInputStream(entry).bufferedReader()
    }

    override fun close() = zip.close()

    /** One XHTML file, read line by line. */
    private class Body(private val reader: BufferedReader, private val n: Int) {
        private val head = StringBuilder()
        private var next: String?

        /** Tag and text of the heading, if the file starts with one. */
        val heading: Pair<String, String>?

        init {
            while (true) {
                val line = reader.readLine() ?: damaged(n)
                head.append(line).append('\n')
                if (line == "<body>") break
                if (head.length > MAX_HEAD) damaged(n)
            }
            next = reader.readLine()
            val tag = next?.let { line -> listOf("h1", "h2").firstOrNull { line.startsWith("<$it>") } }
            heading = tag?.let { it to content(next!!, it) }
            if (tag != null) next = reader.readLine()
        }

        fun checkTitle(title: String, language: String) {
            if (!head.contentEquals(TxtEpubWriter.documentHead(title, language))) damaged(n)
        }

        inline fun forEachParagraph(action: (String) -> Unit) {
            while (true) {
                val line = next ?: damaged(n)
                if (line == "</body>") break
                action(content(line, "p"))
                next = reader.readLine()
            }
            if (reader.readLine() != "</html>" || reader.readLine() != null) damaged(n)
        }

        private fun content(line: String, tag: String): String {
            val open = "<$tag>"
            val close = "</$tag>"
            if (line.length <= open.length + close.length || !line.startsWith(open) || !line.endsWith(close)) damaged(n)
            return unescape(line.substring(open.length, line.length - close.length)) ?: damaged(n)
        }
    }

    companion object {
        /** Added to books split by another rule than 自动: the layout, then the cut lines. */
        const val NOTE = "META-INF/com.zenread.chapters.txt"
        private const val NOTE_HEAD = "1"
        private const val MAX_HEAD = 4096

        /** Spaces at the ends of cut pieces are gone. */
        private const val TRIMMED = 64
        private val IDENTIFIER =
            Regex("<dc:identifier id=\"book-id\">(urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12})</dc:identifier>")
        private val TITLE = Regex("<dc:title>([^<]*)</dc:title>")
        private val CREATOR = Regex("<dc:creator>([^<]*)</dc:creator>")
        private val LANGUAGE = Regex("<dc:language>(zh|en)</dc:language>")

        fun note(layout: TxtLayout, continued: Collection<Int>) =
            "$NOTE_HEAD\n${layout.encode()}\n${continued.sorted().joinToString(",")}\n"

        /** Whether [file] is an EPUB made from a TXT. Reads only the package, not the text. */
        fun isOurs(file: File): Boolean = try {
            open(file).close()
            true
        } catch (_: IOException) {
            false
        }

        /** @throws NotTxtEpubException if [file] was not made from a TXT by this app. */
        fun open(file: File): TxtEpub {
            val zip = ZipFile(file)
            try {
                return TxtEpub(zip, readInfo(zip))
            } catch (e: Throwable) {
                zip.close()
                throw e
            }
        }

        private fun readInfo(zip: ZipFile): Info {
            val names = zip.entries().asSequence().map { it.name }.toList()
            val documents = names.count { it.startsWith("OEBPS/text/") }
            val hasNote = NOTE in names
            if (documents == 0 || names.size != documents + if (hasNote) 7 else 6) throw NotTxtEpubException("Other entries")
            fun text(name: String): String {
                val entry = zip.getEntry(name) ?: throw NotTxtEpubException("No $name")
                return zip.getInputStream(entry).bufferedReader().use { it.readText() }
            }
            val opf = text("OEBPS/content.opf")
            fun find(regex: Regex) = regex.find(opf)?.groupValues?.get(1)
            val identifier = find(IDENTIFIER)
            val title = find(TITLE)?.let(::unescape)
            val language = find(LANGUAGE)
            val creator = find(CREATOR)
            val author = creator?.let(::unescape)
            if (identifier == null || title == null || language == null || (creator != null && author == null) ||
                opf != TxtEpubWriter.packageDocument(title, author, language, identifier, documents) ||
                text("OEBPS/style.css") != TxtEpubWriter.STYLE ||
                text("META-INF/container.xml") != EpubParts.CONTAINER_XML
            ) {
                throw NotTxtEpubException("Not made from a TXT")
            }
            val note = if (hasNote) parseNote(text(NOTE)) else null
            if (note != null && note.layout.documents.size != documents) throw NotTxtEpubException("The note does not fit")
            return Info(title, author, language, identifier, documents, note)
        }

        private fun parseNote(text: String): Note {
            val lines = text.split('\n')
            val layout = lines.getOrNull(1)?.let(TxtLayout::decode)
            val continued = lines.getOrNull(2)?.split(',')?.filter { it.isNotEmpty() }?.map { it.toIntOrNull() }
            if (lines[0] != NOTE_HEAD || layout == null || continued == null || null in continued) {
                throw NotTxtEpubException("Unknown note")
            }
            return Note(layout, continued.filterNotNull().toHashSet())
        }

        private fun damaged(n: Int): Nothing = throw NotTxtEpubException("Unexpected content in file $n")

        /** Undoes [TxtText.escapeXml]; null when [text] holds anything it does not write. */
        fun unescape(text: String): String? {
            if ('<' in text || '>' in text) return null
            if ('&' !in text) return text
            val out = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c != '&') {
                    out.append(c)
                    i++
                    continue
                }
                val (entity, char) = ENTITIES.firstOrNull { text.startsWith(it.first, i) } ?: return null
                out.append(char)
                i += entity.length
            }
            return out.toString()
        }

        private val ENTITIES = listOf("&amp;" to '&', "&lt;" to '<', "&gt;" to '>', "&quot;" to '"', "&apos;" to '\'')
    }
}

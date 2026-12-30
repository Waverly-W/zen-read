package com.zenread.data.sync.engine

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.zenread.core.database.AnnotationEntity
import com.zenread.core.database.BookEntity
import com.zenread.core.database.ZenReadDatabase
import com.zenread.core.datastore.PdfBookRepository
import com.zenread.core.model.ChapterRule
import com.zenread.data.library.BookRepository
import com.zenread.data.library.chapters.BookMoves
import com.zenread.data.library.chapters.BookRechapter
import com.zenread.data.library.chapters.RechapterResult
import com.zenread.data.library.txt.CustomScanResult
import com.zenread.data.sync.testing.MemoryTransport
import com.zenread.data.sync.transport.sha256Hex
import java.io.File
import java.nio.file.Files
import java.util.Optional
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A book whose chapters are redone on one device stays one book on all of them (docs/txt-chapters.md §5). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BookReplacedSyncTest {
    private val root: File = Files.createTempDirectory("zenread-replaced").toFile()
    private val cloud = MemoryTransport()
    private val devices = mutableListOf<Device>()
    private val base = System.currentTimeMillis() - 3_600_000

    private inner class Device(val name: String) {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), ZenReadDatabase::class.java).build()
        val files = File(root, name)
        var reading = false
        val moves = BookMoves(db, files, { emptySet() }, { emptySet() }, { reading })
        val store = RoomSyncLocalStore(db, files, moves) { System.currentTimeMillis() }
        val engine = SyncEngine(cloud, store, File(files, "cache"), name)
        val books = BookRepository(db.bookDao(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, Optional.empty(), PdfBookRepository(ApplicationProvider.getApplicationContext()))
        val rechapter = BookRechapter(db, books, moves, Dispatchers.Unconfined)

        init {
            devices += this
        }

        suspend fun addBook(): BookEntity {
            val hash = sha256Hex(epub)
            val file = moves.mover.bookFile(hash).apply { parentFile!!.mkdirs(); writeBytes(epub) }
            db.bookDao().insert(
                BookEntity(
                    title = "夜", author = "", format = "EPUB", filePath = file.absolutePath, coverPath = null, fileHash = hash,
                    lastLocation = null, progress = 0f, createdAt = base, lastReadAt = null,
                ),
            )
            return book()
        }

        suspend fun highlight(cfi: String, note: String? = null, at: Long = base + 10, text: String = "字"): AnnotationEntity {
            val id = db.annotationDao().insert(
                AnnotationEntity(
                    bookId = book().id, type = "HIGHLIGHT", cfi = cfi, text = text, chapter = "", color = "F6C945",
                    note = note, position = 0.1f, createdAt = at, updatedAt = at,
                ),
            )
            return db.annotationDao().get(id)!!
        }

        suspend fun redo(rule: ChapterRule) {
            val plan = rechapter.presets(book().id)!!.getValue(rule)
            assertEquals(RechapterResult.Done, rechapter.apply(book().id, plan))
        }

        suspend fun book() = db.syncDao().books().single()
        suspend fun marks() = db.syncDao().annotations().sortedBy { it.createdAt }
        suspend fun sync() = engine.sync(SyncOptions())
    }

    @After
    fun tearDown() {
        devices.forEach { it.db.close() }
        root.deleteRecursively()
    }

    /** 自动 finds nothing in it: one file whose heading is the title; 【】 finds two chapters of four lines. */
    private val epub: ByteArray by lazy {
        val lines = listOf("【一】", "甲甲甲甲甲", "乙乙乙乙乙", "丙丙丙丙丙", "【二】", "丁丁丁丁丁", "戊戊戊戊戊", "己己己己己")
        // `TxtToEpub` is internal to data:library; the importer's output for these lines is kept as a resource.
        javaClass.getResourceAsStream("/txt-night.epub")!!.readBytes().also { bytes ->
            val file = File(root, "check.epub").apply { writeBytes(bytes) }
            ZipFile(file).use { zip ->
                val body = zip.getInputStream(ZipEntry("OEBPS/text/00001.xhtml")).readBytes().toString(Charsets.UTF_8)
                assertTrue(lines.all { "<p>$it</p>" in body })
            }
        }
    }

    private fun Device.assertSame(other: Device) = runBlocking {
        fun BookEntity.shared() = listOf(fileHash, title, lastLocation, progress, lastReadAt, hidden, hiddenUpdatedAt, updatedAt)
        fun AnnotationEntity.shared() = copy(id = 0, bookId = 0)
        assertEquals(other.book().shared(), book().shared())
        assertEquals(other.marks().map { it.shared() }, marks().map { it.shared() })
    }

    @Test
    fun theOtherDeviceKeepsItsBookAndFollows() = runBlocking {
        val a = Device("a")
        val b = Device("b")
        val old = a.addBook()
        a.highlight("epubcfi(/6/2!/4/14,/1:1,/1:3)", note = "笔记")
        a.highlight("epubcfi(/6/2!/4,/10/1:2,/14/1:2)", at = base + 20, text = "丙丙丙\n【二】\n丁丁")
        a.db.bookDao().updateProgress(old.id, "epubcfi(/6/2!/4/16/1:0)", 0.7f, base + 30)
        a.db.bookDao().setHidden(listOf(old.id), true, base + 40)
        a.sync()
        b.sync()
        b.addFile()
        val onB = b.book()
        b.db.openHelper.writableDatabase.execSQL("INSERT INTO book_finishes VALUES (${onB.id}, 'f', 5, 0)")

        a.redo(ChapterRule.Brackets)
        a.sync()
        b.sync()

        val now = b.book()
        assertEquals("the row, and all that hangs on it, stays", onB.id, now.id)
        assertNotEquals(old.fileHash, now.fileHash)
        assertEquals("epubcfi(/6/4!/4/6/1:0)", now.lastLocation)
        assertTrue(now.hidden)
        a.assertSame(b)
        assertEquals(
            listOf("epubcfi(/6/4!/4/4,/1:1,/1:3)", "epubcfi(/6/2!/4,/8/1:2,/9:0)", "epubcfi(/6/4!/4,/2/1:0,/4/1:2)"),
            b.marks().map { it.cfi },
        )
        assertEquals("made here from the old file", sha256Hex(File(now.filePath).readBytes()), now.fileHash)
        assertFalse(File(onB.filePath).exists())
        assertEquals(1, b.db.openHelper.readableDatabase.query("SELECT * FROM book_finishes").use { it.count })
        assertTrue(File(b.files, "moves").list().isNullOrEmpty())

        // Settled: nothing more to say.
        a.sync()
        assertEquals(0, b.sync().pushed)
        assertEquals(0, a.sync().let { it.pushed + it.pulled })

        // And back to 自动.
        a.redo(ChapterRule.Automatic)
        a.sync()
        b.sync()
        assertEquals(old.fileHash, b.book().fileHash)
        a.assertSame(b)
        // A device that joins now sees one book.
        val c = Device("c")
        c.sync()
        c.assertSame(a)
    }

    private suspend fun Device.addFile() {
        File(book().filePath).apply { parentFile!!.mkdirs(); writeBytes(epub) }
    }

    @Test
    fun whatWasDoneOfflineOnTheOldFileIsNotLost() = runBlocking {
        val a = Device("a")
        val b = Device("b")
        a.addBook()
        val shared = a.highlight("epubcfi(/6/2!/4/14,/1:1,/1:3)")
        a.sync()
        b.sync()

        a.redo(ChapterRule.Brackets)
        a.sync()
        // Meanwhile on b, on the old file.
        val later = System.currentTimeMillis() + 5_000
        val onB = b.marks().single()
        b.db.annotationDao().updateNote(onB.id, "离线写的", later)
        b.highlight("epubcfi(/6/2!/4/18,/1:0,/1:2)", at = later)
        b.db.bookDao().updateProgress(b.book().id, "epubcfi(/6/2!/4/18/1:0)", 0.9f, later)
        b.db.bookDao().updateMetadata(b.book().id, "新书名", "", later)
        repeat(2) { b.sync(); a.sync() }

        a.assertSame(b)
        assertEquals("新书名", a.book().title)
        assertEquals("epubcfi(/6/4!/4/8/1:0)", a.book().lastLocation)
        assertEquals("离线写的", a.marks().single { it.uuid == shared.uuid }.note)
        assertEquals(listOf("epubcfi(/6/4!/4/4,/1:1,/1:3)", "epubcfi(/6/4!/4/8,/1:0,/1:2)"), a.marks().map { it.cfi })
        assertEquals(0, b.sync().let { it.pushed + it.pulled })
    }

    @Test
    fun recordsFromAnOlderVersionAreRewritten() = runBlocking {
        val a = Device("a")
        val old = a.addBook()
        val mark = a.highlight("epubcfi(/6/2!/4/14,/1:1,/1:3)")
        a.sync()
        a.redo(ChapterRule.Brackets)
        a.sync()
        val now = a.book().fileHash
        // An old app edits the book, reads on and changes the mark, all on the old file.
        val later = System.currentTimeMillis() + 5_000
        val log = SegmentLog(cloud, File(root, "old/segments")) { later }
        val row = a.book().copy(fileHash = old.fileHash, title = "旧版改的", updatedAt = later, lastLocation = "epubcfi(/6/2!/4/10/1:1)", lastReadAt = later)
        log.publish(
            listOf(
                row.record("old"),
                row.progressRecord("old")!!,
                mark.copy(note = "旧版写的", updatedAt = later).record(old.fileHash, "old"),
            ),
            "old",
        )
        repeat(2) { a.sync() }

        assertEquals("no second book", now, a.book().fileHash)
        assertEquals("epubcfi(/6/2!/4/8/1:1)", a.book().lastLocation)
        assertEquals("epubcfi(/6/4!/4/4,/1:1,/1:3)" to "旧版写的", a.marks().single().let { it.cfi to it.note })
        // What the old app and the web read: the old file is deleted, the mark is on the new one.
        val records = log.read().records
        assertTrue(records.getValue("book/${old.fileHash}").deleted)
        assertFalse(records.getValue("book/$now").deleted)
        assertEquals(now, records.getValue("annotation/${mark.uuid}").data!!.decodeOrNull(AnnotationData.serializer())!!.book)
        assertEquals(0, a.sync().let { it.pushed + it.pulled })
    }

    @Test
    fun twoDevicesRedoingTheSameBookAgree() = runBlocking {
        val a = Device("a")
        val b = Device("b")
        a.addBook()
        a.highlight("epubcfi(/6/2!/4/14,/1:1,/1:3)")
        a.sync()
        b.sync()
        b.addFile()

        a.redo(ChapterRule.Brackets)
        // Another split.
        val custom = b.rechapter.custom(b.book().id, ChapterRule.Custom("x", "", "^[丙戊]"))
        val plan = (custom as CustomScanResult.Found).plan
        assertEquals(RechapterResult.Done, b.rechapter.apply(b.book().id, plan))
        assertNotEquals(a.book().fileHash, b.book().fileHash)

        a.sync()
        b.engine.sync(SyncOptions())
        a.sync()
        b.sync()
        a.sync()
        a.assertSame(b)
        assertEquals(1, a.marks().size)
        assertEquals(0, b.sync().let { it.pushed + it.pulled })
    }

    @Test
    fun anOpenBookWaitsForTheNextSync() = runBlocking {
        val a = Device("a")
        val b = Device("b")
        a.addBook()
        a.highlight("epubcfi(/6/2!/4/14,/1:1,/1:3)")
        a.sync()
        b.sync()
        a.redo(ChapterRule.Brackets)
        a.sync()

        val before = b.book()
        b.reading = true
        b.sync()
        assertEquals(before, b.book())
        assertEquals("epubcfi(/6/2!/4/14,/1:1,/1:3)", b.marks().single().cfi)
        b.reading = false
        b.sync()
        a.assertSame(b)
    }

    @Test
    fun deletingTheNewBookDeletesItEverywhere() = runBlocking {
        val a = Device("a")
        val b = Device("b")
        a.addBook()
        a.sync()
        b.sync()
        a.redo(ChapterRule.Brackets)
        a.sync()
        a.books.delete(a.books.getBook(a.book().id)!!)
        a.sync()
        b.sync()
        assertTrue(b.db.syncDao().books().isEmpty())
        // The same TXT imported again is a new book that stays.
        val again = a.addBookNow()
        a.sync()
        b.sync()
        assertEquals(again.fileHash, b.book().fileHash)
        a.sync()
        assertEquals(again.fileHash, a.book().fileHash)
        assertNull(a.book().lastLocation)
    }

    private suspend fun Device.addBookNow(): BookEntity {
        val hash = sha256Hex(epub)
        db.bookDao().insert(
            BookEntity(
                title = "夜", author = "", format = "EPUB", filePath = moves.mover.bookFile(hash).absolutePath, coverPath = null,
                fileHash = hash, lastLocation = null, progress = 0f, createdAt = System.currentTimeMillis() + 10_000, lastReadAt = null,
            ),
        )
        return book()
    }
}

package com.zenread.data.library.chapters

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.zenread.core.common.BookMove
import com.zenread.core.common.BookMoveListener
import com.zenread.core.database.AnnotationEntity
import com.zenread.core.database.BookEntity
import com.zenread.core.database.BookReplacementEntity
import com.zenread.core.database.ZenReadDatabase
import com.zenread.core.database.asModel
import com.zenread.core.datastore.PdfBookRepository
import com.zenread.core.model.ChapterRule
import com.zenread.data.library.BookRepository
import com.zenread.data.library.txt.TxtEpub
import com.zenread.data.library.txt.TxtToEpub
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Optional
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Redoing the chapters of a book in the library: nothing on it may be lost (docs/txt-chapters.md §4). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BookRechapterTest {
    private val files: File = Files.createTempDirectory("rechapter").toFile()
    private lateinit var db: ZenReadDatabase
    private val moved = mutableListOf<BookMove>()
    private var open = false
    private lateinit var moves: BookMoves
    private lateinit var rechapter: BookRechapter

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), ZenReadDatabase::class.java)
            .allowMainThreadQueries().build()
        val listener = object : BookMoveListener {
            override suspend fun onBookMoved(move: BookMove) {
                moved += move
            }
        }
        moves = BookMoves(db, files, { setOf(listener) }, { emptySet() }, { open })
        val books = BookRepository(db.bookDao(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, Optional.empty(), PdfBookRepository(ApplicationProvider.getApplicationContext()))
        rechapter = BookRechapter(db, books, moves, Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        db.close()
        files.deleteRecursively()
    }

    private val text = buildString {
        for (c in 1..3) {
            appendLine("【第${c}夜】")
            for (p in 1..4) appendLine("第${c}夜的第${p}段，写得足够长，好让每一夜都像一章。😀 & <b>")
        }
    }

    private suspend fun addBook(): BookEntity {
        val temp = File.createTempFile("import", ".epub", files)
        temp.outputStream().use { out -> TxtToEpub.convert("夜.txt", { text.byteInputStream() }, out) }
        val hash = MessageDigest.getInstance("SHA-256").digest(temp.readBytes()).joinToString("") { "%02x".format(it) }
        val file = moves.mover.bookFile(hash).apply { parentFile!!.mkdirs() }
        temp.renameTo(file)
        val cover = moves.mover.coverFile(hash).apply { parentFile!!.mkdirs(); writeText("cover") }
        val id = db.bookDao().insert(
            BookEntity(
                title = "我起的书名", author = "某人", format = "EPUB", filePath = file.absolutePath, coverPath = cover.absolutePath,
                fileHash = hash, lastLocation = cfi(6, "/1:3"), progress = 0.4f, createdAt = 1000, lastReadAt = 2000,
                groupUuid = "folder", groupUpdatedAt = 3, hidden = true, hiddenUpdatedAt = 4,
            ),
        )
        return db.bookDao().get(id)!!
    }

    /** The import finds no chapters here: one file, the book's title as its heading, then the lines. */
    private fun cfi(line: Int, rest: String) = "epubcfi(/6/2!/4/${2 * (line + 2)}$rest)"

    private suspend fun mark(book: BookEntity, cfi: String, text: String = "t", type: String = "HIGHLIGHT", note: String? = null): AnnotationEntity {
        val id = db.annotationDao().insert(
            AnnotationEntity(
                bookId = book.id, type = type, cfi = cfi, text = text, chapter = "夜", color = "F6C945", note = note,
                position = 0.2f, createdAt = 50, updatedAt = 60,
            ),
        )
        return db.annotationDao().get(id)!!
    }

    private suspend fun plan(book: BookEntity, rule: ChapterRule) = rechapter.presets(book.id)!!.getValue(rule)
    private suspend fun marks() = db.syncDao().annotations().sortedBy { it.createdAt }

    @Test
    fun everythingOnTheBookFollows() = runBlocking {
        val book = addBook()
        assertTrue(rechapter.canRedo(book.asModel()))
        val plain = mark(book, "epubcfi(/6/2!/4/14,/1:2,/1:9)", note = "笔记")
        // From line 3 over the heading at line 5 to line 6.
        val long = mark(book, "epubcfi(/6/2!/4,/10/1:1,/16/1:4)", text = "a\nb\n【第2夜】\nc")
        db.tagDao().replaceTags(long.id, listOf("标签"), 70)
        val bookmark = mark(book, "epubcfi(/6/2!/4,/10/1:0,/20/1:4)", type = "BOOKMARK")
        val original = File(book.filePath).readBytes()

        assertEquals(RechapterResult.Done, rechapter.apply(book.id, plan(book, ChapterRule.Brackets)))

        val now = db.bookDao().get(book.id)!!
        assertNotEquals(book.fileHash, now.fileHash)
        assertEquals(
            book.copy(
                fileHash = now.fileHash, filePath = now.filePath, coverPath = now.coverPath,
                lastLocation = "epubcfi(/6/4!/4/4/1:3)", updatedAt = now.updatedAt,
            ),
            now,
        )
        assertTrue(now.updatedAt > book.updatedAt)
        assertEquals("cover", File(now.coverPath!!).readText())
        assertTrue(TxtEpub.isOurs(File(now.filePath)))
        assertFalse("the old file is gone", File(book.filePath).exists())
        assertFalse(File(book.coverPath!!).exists())
        assertEquals("nothing else is left", listOf(now.fileHash + ".epub"), File(files, "books").list()!!.toList())
        assertTrue(File(files, "moves").list().isNullOrEmpty())

        val all = marks()
        assertEquals(4, all.size)
        val movedPlain = all.single { it.uuid == plain.uuid }
        assertEquals(plain.copy(cfi = "epubcfi(/6/4!/4/2,/1:2,/1:9)", chapter = "【第2夜】", updatedAt = 62), movedPlain)
        val first = all.single { it.uuid == long.uuid }
        assertEquals("epubcfi(/6/2!/4,/8/1:1,/11:0)" to "a\nb", first.cfi to first.text)
        val second = all.single { it.createdAt == long.createdAt + 1 }
        assertEquals("epubcfi(/6/4!/4,/2/1:0,/4/1:4)" to "【第2夜】\nc", second.cfi to second.text)
        assertEquals(listOf("标签"), db.tagDao().rawTags(second.id))
        assertEquals("epubcfi(/6/2!/4,/8/1:0,/11:0)", all.single { it.uuid == bookmark.uuid }.cfi)

        assertEquals(listOf(book.fileHash), db.syncDao().tombstones().map { it.syncId })
        assertEquals(listOf(Triple(book.id, book.fileHash, now.fileHash)), moved.map { Triple(it.bookId, it.oldHash, it.newHash) })
        assertEquals("epubcfi(/6/4!/4/4/1:3)", moved.single().mapLocation(book.lastLocation!!))

        // And back: the imported file again, everything where it was.
        assertEquals(RechapterResult.Done, rechapter.apply(book.id, plan(now, ChapterRule.Automatic)))
        val back = db.bookDao().get(book.id)!!
        assertEquals(book.fileHash to book.lastLocation, back.fileHash to back.lastLocation)
        assertArrayEquals(original, File(back.filePath).readBytes())
        assertEquals(plain.cfi, marks().single { it.uuid == plain.uuid }.cfi)
        assertEquals("only the file in between is deleted", listOf(now.fileHash), db.syncDao().tombstones().map { it.syncId })
        assertEquals(RechapterResult.Unchanged, rechapter.apply(book.id, plan(back, ChapterRule.Automatic)))
    }

    @Test
    fun statisticsStay() = runBlocking {
        val book = addBook()
        addStatistics(book.id)
        rechapter.apply(book.id, plan(book, ChapterRule.Brackets))
        assertEquals(1, count("SELECT COUNT(*) FROM reading_sessions WHERE book_id = ${book.id}"))
        assertEquals(1, count("SELECT COUNT(*) FROM book_finishes WHERE book_id = ${book.id}"))
    }

    @Test
    fun anOpenBookIsLeftAlone() = runBlocking {
        val book = addBook()
        val plan = plan(book, ChapterRule.Brackets)
        open = true
        assertEquals(RechapterResult.InUse, rechapter.apply(book.id, plan))
        assertEquals(book, db.bookDao().get(book.id))
    }

    @Test
    fun aFailureLeavesTheOldBook() = runBlocking {
        val book = addBook()
        val plan = plan(book, ChapterRule.Brackets)
        val mark = mark(book, "epubcfi(/6/2!/4/14,/1:2,/1:9)")
        // The new file cannot be put in place: its name is taken by a folder.
        val probe = BookMoves.write(File(book.filePath), plan.layout, File(files, "probe"))
        File(moves.mover.bookFile(probe), "x").mkdirs()
        assertEquals(RechapterResult.Failed, rechapter.apply(book.id, plan))
        assertEquals(book, db.bookDao().get(book.id))
        assertEquals(listOf(mark), marks())
        assertTrue(File(book.filePath).isFile)
        assertTrue(File(files, "moves").list().isNullOrEmpty())
    }

    @Test
    fun recover_sortsOutWhatAKilledProcessLeft() = runBlocking {
        val book = addBook()
        val plan = plan(book, ChapterRule.Brackets)
        val target = File(files, "new")
        val hash = BookMoves.write(File(book.filePath), plan.layout, target)
        val old = TxtEpub.open(File(book.filePath)).use { epub -> epub.forEachLine { _, _, _ -> } }
        val note = BookMoves.Note(book.fileHash, hash, old.encode(), plan.layout.encode())

        // Killed before the database changed.
        moves.begin(note)
        moves.tempFile()
        target.copyTo(moves.mover.bookFile(hash))
        moves.recover()
        assertTrue(File(book.filePath).isFile)
        assertFalse(moves.mover.bookFile(hash).exists())
        assertTrue(File(files, "moves").list().isNullOrEmpty())
        assertTrue(moved.isEmpty())

        // Killed right after.
        moves.begin(note)
        target.copyTo(moves.mover.bookFile(hash))
        moves.mover.move(BookReplacementEntity(book.fileHash, hash, 9, note.oldLayout, note.newLayout), updatedAt = 9)
        moves.recover()
        assertFalse(File(book.filePath).exists())
        assertTrue(File(db.bookDao().get(book.id)!!.filePath).isFile)
        assertEquals(1, moved.size)
    }

    @Test
    fun theSameTxtIsFoundAgain() = runBlocking {
        val book = addBook()
        val imported = File(book.filePath).copyTo(File(files, "again.epub"))
        rechapter.apply(book.id, plan(book, ChapterRule.Brackets))
        val found = RechapteredBooks(db, moves)
        assertEquals(RechapteredBooks.Found(book.id, restored = false), found.find(book.fileHash, imported))
        // A synced book without its file gets it from the TXT.
        val now = db.bookDao().get(book.id)!!
        val bytes = File(now.filePath).readBytes()
        File(now.filePath).delete()
        assertEquals(RechapteredBooks.Found(book.id, restored = true), found.find(book.fileHash, imported))
        assertArrayEquals(bytes, File(now.filePath).readBytes())
        // Deleted: importing brings back the plain import.
        db.bookDao().delete(book.id)
        assertNull(found.find(book.fileHash, imported))
    }

    @Test
    fun aBookThatIsAlreadyThereTwiceBecomesOne() = runBlocking {
        val book = addBook()
        val plan = plan(book, ChapterRule.Brackets)
        val hash = BookMoves.write(File(book.filePath), plan.layout, File(files, "probe"))
        val twin = db.bookDao().insert(
            book.copy(id = 0, fileHash = hash, title = "别的", lastReadAt = 9000, lastLocation = "epubcfi(/6/6!/4/2/1:0)", hidden = false, hiddenUpdatedAt = 0),
        )
        mark(book, "epubcfi(/6/2!/4/14,/1:2,/1:9)", note = "一")
        mark(db.bookDao().get(twin)!!, "epubcfi(/6/4!/4/2,/1:2,/1:9)", note = "二")
        mark(db.bookDao().get(twin)!!, "epubcfi(/6/4!/4/4,/1:2,/1:9)")
        assertEquals(RechapterResult.Done, rechapter.apply(book.id, plan))
        val now = db.syncDao().books().single()
        assertEquals(book.id, now.id)
        assertEquals("epubcfi(/6/6!/4/2/1:0)", now.lastLocation)
        assertTrue("private stays private", now.hidden)
        assertEquals(2, marks().size)
        assertEquals(setOf("一", "二"), marks().mapNotNull { it.note }.single().split("\n\n").toSet())
    }

    private fun count(sql: String) = db.openHelper.readableDatabase.query(sql).use { it.moveToFirst(); it.getInt(0) }

    private fun addStatistics(bookId: Long) = with(db.openHelper.writableDatabase) {
        execSQL(
            "INSERT INTO reading_sessions (uuid, book_id, mode, started_at, ended_at, local_day, utc_offset_minutes, pages) " +
                "VALUES ('s', $bookId, 'READ', 1, 2, 0, 0, 1)",
        )
        execSQL("INSERT INTO book_finishes VALUES ($bookId, 'f', 5, 0)")
    }
}

package com.zenread.core.database

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.zenread.core.model.ComicBookSettings
import com.zenread.core.model.ComicDoublePage
import com.zenread.core.model.ComicReadingMode
import com.zenread.core.model.ComicScaleType
import com.zenread.core.model.ComicWidePage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), ZenReadDatabase::class.java)

    @Test
    fun migrate2To3_backfillsSyncIdentities() {
        helper.createDatabase(DB, 2).use { db ->
            db.execSQL(
                "INSERT INTO books (id, title, author, format, file_path, cover_path, file_hash, last_location, " +
                    "progress, created_at, last_read_at) VALUES " +
                    "(1, 'One', 'A', 'EPUB', '/books/a.epub', NULL, 'hash-a', 'epubcfi(/6/2)', 0.5, 1000, 2000), " +
                    "(2, 'Two', 'B', 'PDF', '/books/b.pdf', '/covers/b', 'hash-b', NULL, 0, 3000, NULL)",
            )
            for (i in 1..20) {
                db.execSQL(
                    "INSERT INTO annotations (book_id, type, cfi, text, chapter, color, note, position, " +
                        "created_at, updated_at) VALUES (1, 'HIGHLIGHT', 'cfi-$i', 'text', 'ch', 'F6C945', NULL, 0.1, $i, $i)",
                )
            }
        }

        helper.runMigrationsAndValidate(DB, 3, true, MIGRATION_2_3).use { db ->
            db.query("SELECT id, updated_at, created_at FROM books ORDER BY id").use { c ->
                assertEquals(2, c.count)
                while (c.moveToNext()) assertEquals(c.getLong(2), c.getLong(1))
            }
            val uuids = mutableListOf<String>()
            db.query("SELECT uuid FROM annotations").use { c ->
                while (c.moveToNext()) uuids += c.getString(0)
            }
            assertEquals(20, uuids.size)
            assertEquals("every annotation gets its own id", 20, uuids.toSet().size)
            assertTrue(uuids.all { UUID_V4.matches(it) })
            db.query("SELECT COUNT(*) FROM sync_tombstones").use { c ->
                c.moveToFirst()
                assertEquals(0, c.getInt(0))
            }
        }
    }

    @Test
    fun deletesRecordTombstones() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val bookId = db.bookDao().insert(
                BookEntity(
                    title = "T", author = "A", format = "EPUB", filePath = "/f", coverPath = null,
                    fileHash = "hash", lastLocation = null, progress = 0f, createdAt = 5, lastReadAt = null,
                ),
            )
            assertEquals(5L, db.bookDao().get(bookId)!!.updatedAt)
            val annotationId = db.annotationDao().insert(
                AnnotationEntity(
                    bookId = bookId, type = "HIGHLIGHT", cfi = "c", text = "t", chapter = "", color = "F6C945",
                    note = null, position = 0f, createdAt = 1, updatedAt = 1,
                ),
            )
            val uuid = db.annotationDao().get(annotationId)!!.uuid
            db.annotationDao().delete(annotationId)
            assertNull(db.annotationDao().get(annotationId))
            db.bookDao().delete(bookId)

            val tombstones = db.syncDao().tombstones().associateBy { it.kind to it.syncId }
            assertTrue((SyncTombstoneEntity.KIND_ANNOTATION to uuid) in tombstones)
            assertTrue((SyncTombstoneEntity.KIND_BOOK to "hash") in tombstones)
        } finally {
            db.close()
        }
    }

    @Test
    fun migrate3To4_addsReadingStatsTablesThatCascadeWithBooks() {
        helper.createDatabase(DB, 3).use { db ->
            db.execSQL(
                "INSERT INTO books (id, title, author, format, file_path, cover_path, file_hash, last_location, " +
                    "progress, created_at, last_read_at, updated_at) VALUES " +
                    "(1, 'One', 'A', 'EPUB', '/books/a.epub', NULL, 'hash-a', NULL, 0.5, 1000, 2000, 1000), " +
                    "(2, 'Two', 'B', 'PDF', '/books/b.pdf', NULL, 'hash-b', NULL, 0, 3000, NULL, 3000)",
            )
        }

        helper.runMigrationsAndValidate(DB, 4, true, MIGRATION_3_4).use { db ->
            db.query("SELECT COUNT(*) FROM books").use { c ->
                c.moveToFirst()
                assertEquals("existing rows survive", 2, c.getInt(0))
            }
            db.execSQL("PRAGMA foreign_keys = ON")
            db.execSQL(
                "INSERT INTO reading_sessions (uuid, book_id, mode, started_at, ended_at, local_day, " +
                    "utc_offset_minutes, pages) VALUES ('s1', 1, 'READ', 0, 60000, 20419, 480, 3), " +
                    "('s2', 2, 'LISTEN', 0, 1000, 20419, 480, 0)",
            )
            db.execSQL("INSERT INTO book_finishes (book_id, uuid, finished_at, local_day) VALUES (1, 'f1', 5, 20419)")
            db.execSQL("DELETE FROM books WHERE id = 1")
            db.query("SELECT uuid FROM reading_sessions").use { c ->
                assertEquals(1, c.count)
                c.moveToFirst()
                assertEquals("s2", c.getString(0))
            }
            db.query("SELECT COUNT(*) FROM book_finishes").use { c ->
                c.moveToFirst()
                assertEquals(0, c.getInt(0))
            }
        }
    }

    @Test
    fun migrate4To5_addsGroupsAndLeavesBooksUngrouped() {
        helper.createDatabase(DB, 4).use { db ->
            db.execSQL(
                "INSERT INTO books (id, title, author, format, file_path, cover_path, file_hash, last_location, " +
                    "progress, created_at, last_read_at, updated_at) VALUES " +
                    "(1, 'One', 'A', 'EPUB', '/books/a.epub', NULL, 'hash-a', NULL, 0.5, 1000, 2000, 1000)",
            )
        }

        helper.runMigrationsAndValidate(DB, 5, true).use { db ->
            db.query("SELECT group_uuid, group_updated_at FROM books").use { c ->
                assertEquals(1, c.count)
                c.moveToFirst()
                assertTrue(c.isNull(0))
                assertEquals(0L, c.getLong(1))
            }
            db.execSQL("INSERT INTO book_groups (uuid, name, created_at, updated_at) VALUES ('g', 'Novels', 1, 1)")
            db.execSQL("UPDATE books SET group_uuid = 'g', group_updated_at = 5")
            db.query("SELECT b.title FROM books b JOIN book_groups g ON g.uuid = b.group_uuid").use { c ->
                assertEquals(1, c.count)
            }
        }
    }

    @Test
    fun migrate5To6_leavesBooksPublic() {
        helper.createDatabase(DB, 5).use { db ->
            db.execSQL(
                "INSERT INTO books (id, title, author, format, file_path, cover_path, file_hash, last_location, " +
                    "progress, created_at, last_read_at, updated_at, group_uuid, group_updated_at) VALUES " +
                    "(1, 'One', 'A', 'EPUB', '/books/a.epub', NULL, 'hash-a', NULL, 0.5, 1000, 2000, 1000, NULL, 0)",
            )
        }
        helper.runMigrationsAndValidate(DB, 6, true).use { db ->
            db.query("SELECT hidden, hidden_updated_at FROM books").use { c ->
                assertEquals(1, c.count)
                c.moveToFirst()
                assertEquals(0, c.getInt(0))
                assertEquals(0L, c.getLong(1))
            }
        }
    }

    @Test
    fun migrate6To7_addsComicBookSettingsThatCascadeWithBooks() {
        helper.createDatabase(DB, 6).use { db ->
            db.execSQL(
                "INSERT INTO books (id, title, author, format, file_path, cover_path, file_hash, last_location, " +
                    "progress, created_at, last_read_at, updated_at, group_uuid, group_updated_at, hidden, " +
                    "hidden_updated_at) VALUES " +
                    "(1, 'One', 'A', 'CBZ', '/books/a.cbz', NULL, 'hash-a', NULL, 0.5, 1000, 2000, 1000, NULL, 0, 0, 0), " +
                    "(2, 'Two', 'B', 'CBZ', '/books/b.cbz', NULL, 'hash-b', NULL, 0, 3000, NULL, 3000, NULL, 0, 0, 0)",
            )
        }
        helper.runMigrationsAndValidate(DB, 7, true).use { db ->
            db.query("SELECT COUNT(*) FROM books").use { c ->
                c.moveToFirst()
                assertEquals("existing rows survive", 2, c.getInt(0))
            }
            db.query("SELECT COUNT(*) FROM comic_book_settings").use { c ->
                c.moveToFirst()
                assertEquals("no book gets settings of its own", 0, c.getInt(0))
            }
            db.execSQL("PRAGMA foreign_keys = ON")
            db.execSQL("INSERT INTO comic_book_settings (book_id, reading_mode, updated_at) VALUES (1, 'PAGED_RTL', 5)")
            db.execSQL("INSERT INTO comic_book_settings (book_id, crop_borders, updated_at) VALUES (2, 1, 6)")
            db.query("SELECT spread_offset, scale_type, double_page, split_wide FROM comic_book_settings WHERE book_id = 1").use { c ->
                c.moveToFirst()
                assertEquals(0, c.getInt(0))
                assertTrue(c.isNull(1) && c.isNull(2) && c.isNull(3))
            }
            db.execSQL("DELETE FROM books WHERE id = 1")
            db.query("SELECT book_id FROM comic_book_settings").use { c ->
                assertEquals(1, c.count)
                c.moveToFirst()
                assertEquals(2L, c.getLong(0))
            }
        }
    }

    @Test
    fun comicBookSettingsDao_upsertsReadsBackAndDeletes() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val id = db.bookDao().insert(
                BookEntity(
                    title = "C", author = "", format = "CBZ", filePath = "/c", coverPath = null, fileHash = "c",
                    lastLocation = null, progress = 0f, createdAt = 1, lastReadAt = null,
                ),
            )
            val dao = db.comicBookSettingsDao()
            assertNull(dao.observe(id).first())

            val settings = ComicBookSettings(
                readingMode = ComicReadingMode.WEBTOON,
                doublePage = ComicDoublePage.ON,
                spreadOffset = 1,
                cropBorders = false,
                widePage = ComicWidePage.SPLIT,
            )
            dao.upsert(settings.toEntity(id, updatedAt = 10))
            val row = dao.observe(id).first()!!
            assertEquals("WEBTOON", row.readingMode)
            assertEquals("SPLIT", row.splitWide)
            assertNull(row.scaleType)
            assertEquals(10L, row.updatedAt)
            assertEquals(settings, row.asModel())

            dao.update(id) { it!!.copy(scaleType = "FIT_WIDTH", updatedAt = 11) }
            assertEquals(ComicScaleType.FIT_WIDTH, dao.get(id)!!.asModel().scaleType)
            dao.update(id) { null }
            assertEquals("null transform writes nothing", 11L, dao.get(id)!!.updatedAt)

            dao.delete(id)
            assertNull(dao.get(id))
            dao.upsert(settings.toEntity(id, updatedAt = 12))
            db.bookDao().delete(id)
            assertNull("deleted with the book", dao.get(id))
        } finally {
            db.close()
        }
    }

    @Test
    fun comicBookSettings_unknownEnumNamesReadAsNull() {
        val row = ComicBookSettingsEntity(
            bookId = 1, readingMode = "PANELS", scaleType = "", doublePage = "on", cropBorders = true,
            splitWide = "FOLD", spreadOffset = 1, updatedAt = 0,
        )
        assertEquals(ComicBookSettings(spreadOffset = 1, cropBorders = true), row.asModel())
    }

    @Test
    fun privateBooks_areLeftOutOfStatisticsLists() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            fun book(hash: String) = BookEntity(
                title = hash, author = "", format = "EPUB", filePath = "/$hash", coverPath = null, fileHash = hash,
                lastLocation = null, progress = 0f, createdAt = 1, lastReadAt = null,
            )
            val open = db.bookDao().insert(book("open"))
            val secret = db.bookDao().insert(book("secret"))
            val stats = db.readingStatsDao()
            listOf(open, secret).forEachIndexed { i, id ->
                stats.upsertSession(ReadingSessionEntity("s$i", id, "READ", 0, 60_000, 20_000, 0, 1))
                stats.insertFinish(BookFinishEntity(id, "f$i", 5, 20_000))
            }
            db.bookDao().setHidden(listOf(secret), hidden = true, now = 9)

            assertEquals(listOf(open), stats.observeBookTotals().first().map { it.bookId })
            assertEquals(listOf(open), stats.observeFinishedBooks().first().map { it.bookId })
            assertEquals(1, stats.observeFinishedCount().first())
            assertTrue(db.bookDao().get(secret)!!.hidden)
            assertEquals(9L, db.bookDao().get(secret)!!.hiddenUpdatedAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun deletingAGroup_ungroupsItsBooksAndRecordsATombstone() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val id = db.bookDao().insert(
                BookEntity(
                    title = "One", author = "A", format = "EPUB", filePath = "/a", coverPath = null, fileHash = "h",
                    lastLocation = null, progress = 0f, createdAt = 1, lastReadAt = null,
                ),
            )
            val groups = db.bookGroupDao()
            groups.insert(BookGroupEntity("g", "Novels", 1, 1))
            groups.setGroup(listOf(id), "g", 2)
            assertEquals("g", db.bookDao().get(id)!!.groupUuid)

            groups.delete("g", 3)
            assertNull(groups.get("g"))
            val book = db.bookDao().get(id)!!
            assertNull(book.groupUuid)
            assertEquals(3L, book.groupUpdatedAt)
            assertEquals(
                listOf(SyncTombstoneEntity(SyncTombstoneEntity.KIND_GROUP, "g", 3)),
                db.syncDao().tombstones(),
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun deletingANestedGroup_movesItsBooksAndFoldersUp() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val id = db.bookDao().insert(
                BookEntity(
                    title = "One", author = "A", format = "EPUB", filePath = "/a", coverPath = null, fileHash = "h",
                    lastLocation = null, progress = 0f, createdAt = 1, lastReadAt = null,
                ),
            )
            val groups = db.bookGroupDao()
            groups.insert(BookGroupEntity("top", "Fiction", 1, 1))
            groups.insert(BookGroupEntity("mid", "Novels", 1, 1, parentUuid = "top", parentUpdatedAt = 1))
            groups.insert(BookGroupEntity("leaf", "Russian", 1, 1, parentUuid = "mid", parentUpdatedAt = 1))
            groups.setGroup(listOf(id), "mid", 2)

            groups.delete("mid", 3)
            assertNull(groups.get("mid"))
            val book = db.bookDao().get(id)!!
            assertEquals("top", book.groupUuid)
            assertEquals(3L, book.groupUpdatedAt)
            val leaf = groups.get("leaf")!!
            assertEquals("top", leaf.parentUuid)
            assertEquals(3L, leaf.parentUpdatedAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun migrate9To10_leavesGroupsAtTheTopLevel() {
        helper.createDatabase(DB, 9).use { db ->
            db.execSQL("INSERT INTO book_groups (uuid, name, created_at, updated_at) VALUES ('g', 'Novels', 1, 1)")
        }
        helper.runMigrationsAndValidate(DB, 10, true).use { db ->
            db.query("SELECT parent_uuid, parent_updated_at FROM book_groups").use { c ->
                assertEquals(1, c.count)
                c.moveToFirst()
                assertTrue(c.isNull(0))
                assertEquals(0L, c.getLong(1))
            }
        }
    }

    @Test
    fun migrate2To4_runsBothManualMigrations() {
        helper.createDatabase(DB, 2).close()
        helper.runMigrationsAndValidate(DB, 4, true, MIGRATION_2_3, MIGRATION_3_4).close()
    }

    @Test
    fun readingStatsDao_extendsStretchesAndSumsPerDay() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val bookId = db.bookDao().insert(
                BookEntity(
                    title = "T", author = "A", format = "EPUB", filePath = "/f", coverPath = "/c",
                    fileHash = "hash", lastLocation = null, progress = 0f, createdAt = 5, lastReadAt = null,
                ),
            )
            val dao = db.readingStatsDao()
            val first = ReadingSessionEntity("s1", bookId, ReadingSessionEntity.MODE_READ, 0, 30_000, 10, 480, 1)
            dao.upsertSession(first)
            dao.upsertSession(first.copy(endedAt = 90_000, pages = 4))
            dao.upsertSession(ReadingSessionEntity("s2", bookId, ReadingSessionEntity.MODE_LISTEN, 100_000, 160_000, 10, 480, 0))
            dao.upsertSession(ReadingSessionEntity("s3", bookId, ReadingSessionEntity.MODE_READ, 200_000, 260_000, 11, 480, 2))

            assertEquals(3, dao.sessions().size)
            val days = dao.observeDayTotals().first()
            assertEquals(
                listOf(
                    DayModeTotalRow(10, "LISTEN", 60_000, 0),
                    DayModeTotalRow(10, "READ", 90_000, 4),
                    DayModeTotalRow(11, "READ", 60_000, 2),
                ),
                days.sortedWith(compareBy({ it.day }, { it.mode })),
            )
            assertTrue(dao.insertFinish(BookFinishEntity(bookId, "f1", 1, 10)) > 0)
            assertEquals("second finish ignored", -1L, dao.insertFinish(BookFinishEntity(bookId, "f2", 2, 11)))
            val book = dao.observeBookTotals().first().single()
            assertEquals(210_000L, book.totalMs)
            assertEquals(60_000L, book.listenMs)
            assertEquals(260_000L, book.lastReadAt)
            assertTrue(book.finished)
            assertEquals(210_000L, dao.observeBookTotal(bookId).first())
        } finally {
            db.close()
        }
    }

    @Test
    fun migrate7To8_addsTagTablesThatCascadeWithAnnotations() {
        helper.createDatabase(DB, 7).use { db ->
            db.execSQL(
                "INSERT INTO books (id, title, author, format, file_path, cover_path, file_hash, last_location, " +
                    "progress, created_at, last_read_at, updated_at, group_uuid, group_updated_at, hidden, " +
                    "hidden_updated_at) VALUES (1, 'One', 'A', 'EPUB', '/books/a.epub', NULL, 'hash-a', NULL, 0, " +
                    "1000, NULL, 1000, NULL, 0, 0, 0)",
            )
            db.execSQL(
                "INSERT INTO annotations (id, book_id, type, cfi, text, chapter, color, note, position, created_at, " +
                    "updated_at, uuid) VALUES (1, 1, 'HIGHLIGHT', 'c1', 't', '', 'F6C945', NULL, 0.1, 5, 5, 'u1'), " +
                    "(2, 1, 'HIGHLIGHT', 'c2', 't', '', 'F6C945', 'n', 0.2, 6, 6, 'u2')",
            )
        }
        helper.runMigrationsAndValidate(DB, 8, true, MIGRATION_7_8).use { db ->
            db.query("SELECT tags_updated_at, updated_at FROM annotations ORDER BY id").use { c ->
                assertEquals(2, c.count)
                while (c.moveToNext()) {
                    assertEquals("never tagged", 0L, c.getLong(0))
                    assertTrue("other clocks untouched", c.getLong(1) > 0)
                }
            }
            db.execSQL("PRAGMA foreign_keys = ON")
            db.execSQL("INSERT INTO tags (name, created_at) VALUES ('Quotes', 1)")
            db.query("SELECT COUNT(*) FROM tags WHERE name = 'quotes'").use { c ->
                c.moveToFirst()
                assertEquals("names compare ignoring case", 1, c.getInt(0))
            }
            db.execSQL("INSERT INTO annotation_tags (annotation_id, tag) VALUES (1, 'quotes'), (2, 'Quotes')")
            db.execSQL("DELETE FROM annotations WHERE id = 1")
            db.query("SELECT annotation_id FROM annotation_tags").use { c ->
                assertEquals(1, c.count)
                c.moveToFirst()
                assertEquals(2L, c.getLong(0))
            }
            db.execSQL("DELETE FROM books WHERE id = 1")
            db.query("SELECT COUNT(*) FROM annotation_tags").use { c ->
                c.moveToFirst()
                assertEquals("cascades through the annotation", 0, c.getInt(0))
            }
        }
    }

    @Test
    fun tagDao_replacesCanonicalizesAndPrunes() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val bookId = db.bookDao().insert(
                BookEntity(
                    title = "T", author = "A", format = "EPUB", filePath = "/f", coverPath = null,
                    fileHash = "hash", lastLocation = null, progress = 0f, createdAt = 5, lastReadAt = null,
                ),
            )
            fun mark(cfi: String) = AnnotationEntity(
                bookId = bookId, type = "HIGHLIGHT", cfi = cfi, text = "t", chapter = "", color = "F6C945",
                note = null, position = 0f, createdAt = 1, updatedAt = 1,
            )
            val a = db.annotationDao().insert(mark("a"))
            val b = db.annotationDao().insert(mark("b"))
            val tags = db.tagDao()
            tags.replaceTags(a, listOf("Quotes", "People"), 10)
            tags.replaceTags(b, listOf("quotes"), 11)
            assertEquals(10L, db.annotationDao().get(a)!!.tagsUpdatedAt)
            assertEquals(listOf("quotes"), tags.rawTags(b))
            assertEquals(
                "the first spelling is the canonical one",
                listOf(b to "Quotes"),
                tags.observeLinks().first().filter { it.annotationId == b }.map { it.annotationId to it.name },
            )
            assertEquals(
                listOf(TagUsageRow("Quotes", 2), TagUsageRow("People", 1)),
                tags.observeUsage().first(),
            )
            tags.replaceTags(a, emptyList(), 12)
            assertEquals("unused tags are pruned", listOf("Quotes"), tags.names())
            db.annotationDao().delete(b)
            assertEquals(emptyList<TagUsageRow>(), tags.observeUsage().first())
        } finally {
            db.close()
        }
    }

    @Test
    fun tagDao_keepingUnusedAndNoteWithTagsInOneTransaction() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val bookId = db.bookDao().insert(
                BookEntity(
                    title = "T", author = "A", format = "EPUB", filePath = "/f", coverPath = null,
                    fileHash = "hash", lastLocation = null, progress = 0f, createdAt = 5, lastReadAt = null,
                ),
            )
            val a = db.annotationDao().insert(
                AnnotationEntity(
                    bookId = bookId, type = "HIGHLIGHT", cfi = "a", text = "t", chapter = "", color = "F6C945",
                    note = null, position = 0f, createdAt = 1, updatedAt = 1,
                ),
            )
            val tags = db.tagDao()
            tags.replaceTags(a, listOf("Old"), 10)
            tags.replaceTagsKeepingUnused(a, listOf("New"), 11)
            assertEquals("not pruned until asked", listOf("New", "Old"), tags.names().sorted())
            assertEquals(11L, db.annotationDao().get(a)!!.tagsUpdatedAt)
            tags.pruneUnused()
            assertEquals(listOf("New"), tags.names())

            tags.updateNoteAndTags(a, writeNote = true, note = "n", noteAt = 20, tags = listOf("X"), tagsAt = 21)
            val saved = db.annotationDao().get(a)!!
            assertEquals("n", saved.note)
            assertEquals(20L, saved.updatedAt)
            assertEquals(21L, saved.tagsUpdatedAt)
            assertEquals("replaceTags prunes", listOf("X"), tags.names())

            tags.updateNoteAndTags(a, writeNote = false, note = null, noteAt = 30, tags = null, tagsAt = 31)
            val unchanged = db.annotationDao().get(a)!!
            assertEquals("n", unchanged.note)
            assertEquals(21L, unchanged.tagsUpdatedAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun migrate10To11_addsArticlesThatCascadeWithBooks() {
        helper.createDatabase(DB, 10).use { db ->
            db.execSQL(
                "INSERT INTO books (id, title, author, format, file_path, cover_path, file_hash, last_location, " +
                    "progress, created_at, last_read_at, updated_at, group_uuid, group_updated_at, hidden, " +
                    "hidden_updated_at) VALUES " +
                    "(1, 'One', '', 'EPUB', '/books/a.epub', NULL, 'hash-a', NULL, 0, 1000, NULL, 1000, NULL, 0, 0, 0), " +
                    "(2, 'Two', 'B', 'EPUB', '/books/b.epub', NULL, 'hash-b', NULL, 0, 3000, NULL, 3000, NULL, 0, 0, 0)",
            )
        }
        helper.runMigrationsAndValidate(DB, 11, true).use { db ->
            db.query("SELECT COUNT(*) FROM articles").use { c ->
                c.moveToFirst()
                assertEquals("no book becomes an article", 0, c.getInt(0))
            }
            db.execSQL("PRAGMA foreign_keys = ON")
            db.execSQL(
                "INSERT INTO articles (book_id, url, site_name, saved_at, updated_at) " +
                    "VALUES (1, 'https://example.com/a', 'Example', 5, 5)",
            )
            db.query("SELECT feed_url, published_at FROM articles").use { c ->
                c.moveToFirst()
                assertTrue(c.isNull(0) && c.isNull(1))
            }
            val duplicate = runCatching {
                db.execSQL(
                    "INSERT INTO articles (book_id, url, site_name, saved_at, updated_at) " +
                        "VALUES (2, 'https://example.com/a', 'Example', 6, 6)",
                )
            }
            assertTrue("one article per url", duplicate.isFailure)
            db.execSQL("DELETE FROM books WHERE id = 1")
            db.query("SELECT COUNT(*) FROM articles").use { c ->
                c.moveToFirst()
                assertEquals(0, c.getInt(0))
            }
        }
    }

    @Test
    fun migrate11To12_keepsSessionsAndAllowsArticleStretches() {
        helper.createDatabase(DB, 11).use { db ->
            db.execSQL(
                "INSERT INTO books (id, title, author, format, file_path, cover_path, file_hash, last_location, " +
                    "progress, created_at, last_read_at, updated_at, group_uuid, group_updated_at, hidden, " +
                    "hidden_updated_at) VALUES " +
                    "(1, 'One', '', 'EPUB', '/books/a.epub', NULL, 'hash-a', NULL, 0, 1000, NULL, 1000, NULL, 0, 0, 0)",
            )
            db.execSQL(
                "INSERT INTO reading_sessions (uuid, book_id, mode, started_at, ended_at, local_day, " +
                    "utc_offset_minutes, pages) VALUES ('s1', 1, 'READ', 0, 60000, 10, 480, 3)",
            )
        }
        helper.runMigrationsAndValidate(DB, 12, true).use { db ->
            db.query("SELECT book_id, article_url, pages FROM reading_sessions WHERE uuid = 's1'").use { c ->
                c.moveToFirst()
                assertEquals(1L, c.getLong(0))
                assertTrue(c.isNull(1))
                assertEquals(3, c.getInt(2))
            }
            db.execSQL(
                "INSERT INTO reading_sessions (uuid, book_id, mode, started_at, ended_at, local_day, " +
                    "utc_offset_minutes, pages, article_url) VALUES ('s2', NULL, 'READ', 0, 1000, 10, 480, 0, " +
                    "'https://example.com/a')",
            )
            db.query("SELECT COUNT(*) FROM reading_sessions").use { c ->
                c.moveToFirst()
                assertEquals(2, c.getInt(0))
            }
        }
    }

    @Test
    fun migrate12To13_addsBookReplacements() {
        helper.createDatabase(DB, 12).use { db ->
            db.execSQL(
                "INSERT INTO books (id, title, author, format, file_path, cover_path, file_hash, last_location, " +
                    "progress, created_at, last_read_at) VALUES " +
                    "(1, 'One', 'A', 'EPUB', '/books/a.epub', NULL, 'hash-a', 'epubcfi(/6/2)', 0.5, 1000, 2000)",
            )
        }
        helper.runMigrationsAndValidate(DB, 13, true).use { db ->
            db.execSQL("INSERT INTO book_replacements VALUES ('hash-0', 'hash-a', 5, 't1', 'c1')")
            db.query("SELECT file_hash FROM books").use { c ->
                assertEquals(1, c.count)
                c.moveToFirst()
                assertEquals("hash-a", c.getString(0))
            }
        }
    }

    @Test
    fun articleDao_marksArticlesOnTheLibraryAndLeavesTombstonesToBooks() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            fun book(hash: String, createdAt: Long) = BookEntity(
                title = hash, author = "", format = "EPUB", filePath = "/$hash", coverPath = null, fileHash = hash,
                lastLocation = null, progress = 0f, createdAt = createdAt, lastReadAt = null,
            )
            val bookId = db.bookDao().insert(book("book", 1))
            val articleId = db.bookDao().insert(book("article", 2))
            val dao = db.articleDao()
            val article = ArticleEntity(
                bookId = articleId, url = "https://example.com/a", siteName = "Example", savedAt = 2, updatedAt = 2,
            )
            dao.upsert(article)
            assertEquals(article, dao.findByUrl("https://example.com/a"))
            assertEquals(article, dao.get(articleId))
            assertNull(dao.get(bookId))
            dao.upsert(article.copy(siteName = "Example Site", updatedAt = 3))
            assertEquals(listOf("Example Site"), dao.observeAll().first().map { it.siteName })

            val library = db.bookDao().observeLibrary().first()
            assertEquals("same order as observeAll", db.bookDao().observeAll().first(), library.map { it.book })
            val (articleRow, bookRow) = library
            assertTrue(articleRow.isArticle)
            assertEquals("Example Site", articleRow.siteName)
            assertEquals(false, bookRow.isArticle)
            assertNull(bookRow.siteName)
            val model = articleRow.asModel()
            assertTrue(model.isArticle)
            assertEquals("Example Site", model.siteName)

            dao.delete(articleId)
            assertNull(dao.get(articleId))
            assertTrue("removing the article row writes no tombstone", db.syncDao().tombstones().isEmpty())
            assertEquals(false, db.bookDao().observeLibrary().first().first().isArticle)

            dao.upsert(article)
            db.bookDao().delete(articleId)
            assertNull("deleted with the book", dao.get(articleId))
            assertEquals(
                "only the book's tombstone",
                listOf(SyncTombstoneEntity.KIND_BOOK to "article"),
                db.syncDao().tombstones().map { it.kind to it.syncId },
            )
        } finally {
            db.close()
        }
    }

    private companion object {
        const val DB = "migration-test.db"
        val UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
    }
}

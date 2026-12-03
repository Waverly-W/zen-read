package com.zenread.data.ai.comments

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.zenread.data.sync.engine.ApplyResult
import com.zenread.data.sync.engine.LocalBook
import com.zenread.data.sync.engine.LocalSnapshot
import com.zenread.data.sync.engine.SyncEngine
import com.zenread.data.sync.engine.SyncLocalStore
import com.zenread.data.sync.engine.SyncRecord
import com.zenread.data.sync.transport.RemoteEntry
import com.zenread.data.sync.transport.SyncTransport
import java.io.File
import java.nio.file.Files
import java.util.TreeMap
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Two devices, each with its own comments database, syncing 书友圈 through one cloud. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommentsSyncTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root: File = Files.createTempDirectory("zenread-comments-sync").toFile()
    private val cloud = Cloud()
    private val devices = mutableListOf<Device>()
    private val hash = "a".repeat(64)

    inner class Device(val name: String) {
        val db: CommentsDatabase = Room.inMemoryDatabaseBuilder(context, CommentsDatabase::class.java).allowMainThreadQueries().build()
        val dao get() = db.dao()
        var now = 1_000_000L
        val sync = CommentsSync(db)
        private val engine = SyncEngine(cloud, NoLibrary, File(root, "$name-cache"), name, listOf(sync)) { now }

        init {
            devices += this
        }

        fun sync() = runBlocking { engine.sync(com.zenread.data.sync.engine.SyncOptions(uploadBooks = false)) }

        fun enable(at: Long = tick()) = runBlocking {
            dao.upsertBook(BookCommentsEntity(fileHash = hash, bookId = 7, enabled = true, updatedAt = at))
        }

        /** What the generator writes for one finished chapter. */
        fun generate(section: Int, at: Long = tick(), comments: Int = 2, version: Int = 0) = runBlocking {
            dao.insertComments(
                (0 until comments).map { i ->
                    CommentEntity(
                        id = "$name-$section-$version-$i", fileHash = hash, section = section, paragraph = i, paragraphCfi = "cfi$i",
                        start = 0, end = 4, sentence = "第${i}句。", sentenceHash = i.toLong(), authorId = 3, nick = "马甲", level = 2,
                        avatarSeed = 1, text = "$name 写的第 $i 条", type = "comment", likes = 4, fraction = 0.1f,
                        version = version, createdAt = at,
                    )
                },
            )
            dao.upsertChapter(ChapterStateEntity(hash, section, ChapterStateEntity.DONE, title = "第${section}章", version = version, comments = comments, updatedAt = at))
            dao.upsertMemory(BookMemoryEntity(hash, "{\"by\":\"$name\"}", "", -1, false, at))
        }

        fun comments(section: Int) = runBlocking { dao.generatedComments(hash, section).sortedBy { it.id } }

        fun tick(): Long = ++now
    }

    @After
    fun tearDown() {
        devices.forEach { it.db.close() }
        root.deleteRecursively()
    }

    @Test
    fun generatedChaptersSwitchAndMarksReachTheOtherDevice() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        phone.enable()
        phone.generate(0)
        phone.generate(17)
        runBlocking { phone.dao.setLiked("phone-0-0-1", true, at = phone.tick()) }
        phone.sync()
        assertTrue(cloud.files.keys.containsAll(listOf("ZenRead/v1/comments/$hash/p0.json", "ZenRead/v1/comments/$hash/p1.json", "ZenRead/v1/comments/$hash/memory.json")))

        tablet.sync()
        val book = runBlocking { tablet.dao.book(hash) }!!
        assertTrue(book.enabled)
        assertEquals(0L, book.bookId)
        assertEquals(listOf(0, 17), runBlocking { tablet.dao.chapters(hash) }.map { it.section })
        assertTrue(runBlocking { tablet.dao.chapters(hash) }.all { it.remote })
        val liked = tablet.comments(0).single { it.id == "phone-0-0-1" }
        // The like came through the log before its comment came through the files.
        assertTrue(liked.liked)
        assertEquals(5, liked.likes)
        assertEquals(phone.comments(0).map { it.text }, tablet.comments(0).map { it.text })
        assertTrue(runBlocking { tablet.dao.pendingMarks() }.isEmpty())
        assertEquals("{\"by\":\"phone\"}", runBlocking { tablet.dao.memory(hash) }!!.card)

        // Nothing changed: nothing is uploaded again, and unchanged files are not read again.
        cloud.operations.clear()
        tablet.sync()
        phone.sync()
        assertTrue(cloud.operations.none { it.startsWith("PUT ZenRead/v1/comments") })
        assertTrue(cloud.operations.none { it.startsWith("GET ZenRead/v1/comments") })
    }

    @Test
    fun hidesAndUnlikesFlowBack() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        phone.enable()
        phone.generate(0)
        runBlocking { phone.dao.setLiked("phone-0-0-0", true, at = phone.tick()) }
        phone.sync()
        tablet.sync()
        tablet.now = phone.now + 100
        runBlocking {
            tablet.dao.hide("phone-0-0-1", at = tablet.tick())
            tablet.dao.setLiked("phone-0-0-0", false, at = tablet.tick())
        }
        tablet.sync()
        phone.sync()
        val rows = phone.comments(0).associateBy { it.id }
        assertTrue(rows.getValue("phone-0-0-1").hidden)
        assertFalse(rows.getValue("phone-0-0-0").liked)
        assertEquals(4, rows.getValue("phone-0-0-0").likes)
    }

    @Test
    fun aChapterGeneratedTwiceKeepsTheFirstOnEveryDevice() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        phone.enable(at = 10)
        tablet.enable(at = 10)
        tablet.generate(3, at = 2_000)
        phone.generate(3, at = 1_500)
        tablet.generate(4, at = 2_100)
        tablet.sync()
        phone.sync()
        tablet.sync()
        for (device in listOf(phone, tablet)) {
            assertEquals(listOf("phone-3-0-0", "phone-3-0-1"), device.comments(3).map { it.id })
            assertEquals(listOf("tablet-4-0-0", "tablet-4-0-1"), device.comments(4).map { it.id })
        }
        val pack = CommentPacks.decode(cloud.files.getValue("ZenRead/v1/comments/$hash/p0.json"))!!
        assertEquals(listOf(3, 4), pack.chapters.map { it.section })
        assertEquals(1_500L, pack.chapters[0].updatedAt)
    }

    @Test
    fun regeneratingReplacesTheOldVersionButKeepsLikedComments() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        phone.enable()
        phone.generate(0)
        phone.sync()
        tablet.sync()
        runBlocking { tablet.dao.setLiked("phone-0-0-0", true, at = tablet.tick()) }
        // The phone regenerates chapter 0 (version 1), as the generator does.
        runBlocking { phone.dao.deleteGenerated(hash, 0) }
        phone.generate(0, version = 1)
        phone.sync()
        tablet.sync()
        val ids = tablet.comments(0).map { it.id }
        assertEquals(listOf("phone-0-0-0", "phone-0-1-0", "phone-0-1-1"), ids)
        assertEquals(1, runBlocking { tablet.dao.chapter(hash, 0) }!!.version)
    }

    @Test
    fun clearingGeneratedOnOneDeviceClearsItEverywhere() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        phone.enable()
        phone.generate(0)
        phone.sync()
        tablet.sync()
        assertEquals(1, runBlocking { tablet.dao.chapters(hash) }.size)

        // 「清除已生成」 on the tablet.
        runBlocking {
            tablet.dao.resetBook(hash)
            val book = tablet.dao.book(hash)!!
            tablet.dao.upsertBook(book.copy(castVersion = book.castVersion + 1, updatedAt = tablet.tick() + 1_000))
        }
        tablet.sync()
        assertTrue(cloud.files.keys.none { it.startsWith("ZenRead/v1/comments/$hash/") })
        phone.sync()
        assertTrue(runBlocking { phone.dao.chapters(hash) }.isEmpty())
        assertTrue(phone.comments(0).isEmpty())
        assertNull(runBlocking { phone.dao.memory(hash) })
        assertEquals(1, runBlocking { phone.dao.book(hash) }!!.castVersion)

        // New generations of the new circle sync again.
        phone.generate(1)
        phone.sync()
        tablet.sync()
        assertEquals(listOf(1), runBlocking { tablet.dao.chapters(hash) }.map { it.section })
    }

    @Test
    fun personasSyncAndTheLaterChangeWins() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        fun row(id: Int, nick: String, at: Long, deleted: Boolean = false, enabled: Boolean = true) = PersonaEntity(
            id = id, language = "zh", custom = id > 1000, enabled = enabled, deleted = deleted, updatedAt = at,
            data = """{"id":$id,"nick":"$nick","archetype":"roaster","tone":"短句","len":[3,20],"likes":["funny"]}""",
        )
        runBlocking {
            phone.dao.upsertPersona(row(2_000_000, "自己的", phone.tick()))
            phone.dao.upsertPersona(row(7, "改名了", phone.tick(), enabled = false))
        }
        phone.sync()
        tablet.sync()
        val got = runBlocking { tablet.dao.personas() }.associateBy { it.id }
        assertEquals("自己的", PersonaPool.parseOne(got.getValue(2_000_000).data)!!.nick)
        assertTrue(got.getValue(2_000_000).custom)
        assertFalse(got.getValue(7).enabled)

        // The tablet deletes its copy later; the phone's older edit loses.
        tablet.now = phone.now + 100
        runBlocking { tablet.dao.upsertPersona(got.getValue(2_000_000).copy(deleted = true, updatedAt = tablet.tick())) }
        tablet.sync()
        phone.sync()
        assertTrue(runBlocking { phone.dao.persona(2_000_000) }!!.deleted)

        // Nothing changed: no records are written again.
        val before = cloud.files.toMap()
        phone.sync()
        tablet.sync()
        assertEquals(before.keys, cloud.files.keys)
    }

    @Test
    fun disabledBooksAreNotExchanged() {
        val phone = Device("phone")
        runBlocking { phone.dao.upsertBook(BookCommentsEntity(fileHash = hash, bookId = 1, enabled = false, updatedAt = phone.tick())) }
        phone.generate(0)
        phone.sync()
        assertTrue(cloud.files.keys.none { it.startsWith("ZenRead/v1/comments/") })
    }

    private object NoLibrary : SyncLocalStore {
        override suspend fun snapshot(device: String) = LocalSnapshot(emptyList(), emptyList())
        override suspend fun books(device: String) = emptyList<LocalBook>()
        override suspend fun apply(records: List<SyncRecord>, device: String) = ApplyResult(0, emptyList())
        override fun bookFile(hash: String, extension: String) = File("/nonexistent")
        override fun coverFile(hash: String) = File("/nonexistent")
        override suspend fun setCover(hash: String, cover: File) = Unit
    }

    /** In-memory cloud; listings and stat report the same version (a write counter as ETag). */
    private class Cloud : SyncTransport {
        override val label = "memory"
        override val identity = "memory"
        val files = TreeMap<String, ByteArray>()
        private val versions = HashMap<String, Int>()
        private var counter = 0
        val operations = mutableListOf<String>()

        private fun entry(path: String) = RemoteEntry(path.substringAfterLast('/'), false, files.getValue(path).size.toLong(), etag = "\"${versions[path]}\"")

        override suspend fun list(path: String): List<RemoteEntry>? {
            operations += "LIST $path"
            val prefix = "$path/"
            val children = LinkedHashMap<String, RemoteEntry>()
            for (key in files.keys.filter { it.startsWith(prefix) }) {
                val rest = key.removePrefix(prefix)
                if ('/' !in rest) children[rest] = entry(key) else children.putIfAbsent(rest.substringBefore('/'), RemoteEntry(rest.substringBefore('/'), true))
            }
            return children.values.toList().ifEmpty { null }
        }

        override suspend fun stat(path: String) = if (path in files) entry(path) else null

        override suspend fun read(path: String, maxBytes: Long): ByteArray? {
            operations += "GET $path"
            return files[path]?.copyOf()
        }

        override suspend fun download(path: String, target: File): Boolean {
            val bytes = read(path) ?: return false
            target.parentFile?.mkdirs()
            target.writeBytes(bytes)
            return true
        }

        override suspend fun write(path: String, bytes: ByteArray, contentType: String) {
            operations += "PUT $path"
            files[path] = bytes.copyOf()
            versions[path] = ++counter
        }

        override suspend fun upload(path: String, source: File, sha256Hex: String?, contentType: String) = write(path, source.readBytes(), contentType)

        override suspend fun delete(path: String) {
            operations += "DELETE $path"
            files.remove(path)
            versions.remove(path)
        }

        override suspend fun ensureDirectory(path: String) = Unit
    }
}

package com.zenread.data.sync.engine

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.zenread.core.database.ZenReadDatabase
import com.zenread.data.sync.testing.MemoryTransport
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Contract with the command-line client (`cli/`, the `zenread` npm package).
 *
 * `cli/test/fixtures/interop/` holds what this engine wrote for one book with a reading
 * position and a highlight, plus the segment the CLI publishes on top of it (a newer reading
 * position). The CLI's `test/interop.test.js` checks it still writes exactly that segment;
 * this test checks the app accepts it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CliInteropTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root: File = Files.createTempDirectory("zenread-cli-interop").toFile()
    private val db = Room.inMemoryDatabaseBuilder(context, ZenReadDatabase::class.java).build()

    @After
    fun tearDown() {
        db.close()
        root.deleteRecursively()
    }

    @Test
    fun readingPositionFromTheCli_isAppliedAndNotRepublished() = runBlocking {
        val fixture = File("../../cli/test/fixtures/interop")
        assertTrue("fixture not found at ${fixture.absolutePath}", fixture.isDirectory)
        val cloud = MemoryTransport()
        fixture.walkTopDown().filter { it.isFile }.forEach { cloud.files[it.relativeTo(fixture).invariantSeparatorsPath] = it.readBytes() }

        val store = RoomSyncLocalStore(db, root) { NOW }
        val engine = SyncEngine(cloud, store, File(root, "cache"), "tablet") { NOW }
        val report = engine.sync(SyncOptions(uploadBooks = false))

        val book = db.syncDao().bookByHash(BOOK)!!
        assertEquals("白鲸记", book.title)
        assertEquals("epubcfi(/6/4!/4/2/1:7)", book.lastLocation)
        assertEquals(0.6f, book.progress)
        assertEquals(1_764_200_100_000L, book.lastReadAt)
        assertEquals(1, db.syncDao().annotations().size)
        // The CLI's record normalizes to what the app would write: nothing to send back.
        assertEquals(0, report.pushed)
    }

    private companion object {
        const val BOOK = "c6142cdbbd05b7f761a73a0e6e74bcf2fa20e936985f036e0279faf6016f0104"
        const val NOW = 1_764_200_200_000L
    }
}

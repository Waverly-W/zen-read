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
 * Contract with the web client (`web/`): `web/test/fixtures/interop/` holds the segment it writes on
 * top of the files in `cli/test/fixtures/interop/`. The web client's `test/unit/interop.test.ts`
 * checks it still writes exactly that segment; this test checks the app takes over the edited,
 * new and deleted marks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebInteropTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root: File = Files.createTempDirectory("zenread-web-interop").toFile()
    private val db = Room.inMemoryDatabaseBuilder(context, ZenReadDatabase::class.java).build()

    @After
    fun tearDown() {
        db.close()
        root.deleteRecursively()
    }

    @Test
    fun marksFromTheWebClient_areAppliedAndNotRepublished() = runBlocking {
        val base = File("../../cli/test/fixtures/interop")
        val web = File("../../web/test/fixtures/interop")
        assertTrue("fixtures not found at ${web.absolutePath}", base.isDirectory && web.isDirectory)
        val cloud = MemoryTransport()
        base.walkTopDown().filter { it.isFile }.forEach { cloud.files[it.relativeTo(base).invariantSeparatorsPath] = it.readBytes() }

        // First as the device that made the highlight, then after the web client's edits.
        val store = RoomSyncLocalStore(db, root) { NOW }
        val engine = SyncEngine(cloud, store, File(root, "cache"), "tablet") { NOW }
        engine.sync(SyncOptions(uploadBooks = false))
        assertEquals(listOf("whale"), db.syncDao().annotations().map { it.note })
        web.listFiles()!!.forEach { cloud.files["ZenRead/v1/log/${it.name}"] = it.readBytes() }
        val report = engine.sync(SyncOptions(uploadBooks = false))

        val marks = db.syncDao().annotations().associateBy { it.type.toString() }
        assertEquals(setOf("HIGHLIGHT", "UNDERLINE", "BOOKMARK"), marks.keys)
        assertEquals(3, db.syncDao().annotations().size)
        assertEquals("网页改的 <b>", marks.getValue("HIGHLIGHT").note)
        assertEquals("Call", marks.getValue("UNDERLINE").text)
        assertEquals("epubcfi(/6/4!/4,/2,/8)", marks.getValue("BOOKMARK").cfi)
        // The web client's records normalize to what the app would write: nothing to send back.
        assertEquals(0, report.pushed)
    }

    private companion object {
        const val NOW = 1_764_200_400_000L
    }
}

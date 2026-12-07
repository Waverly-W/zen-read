package com.zenread.data.feeds.rsshub

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.zenread.data.feeds.repo.FeedRepository
import com.zenread.data.feeds.settings.FeedSettingsRepository
import com.zenread.data.feeds.testing.TestClock
import com.zenread.data.feeds.testing.candidate
import com.zenread.data.feeds.testing.testFeedsDatabase
import com.zenread.data.feeds.testing.testStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RssHubTest {
    @Test
    fun routes() {
        assertTrue(RssHub.isRoute("/bilibili/user/video/2267573"))
        assertTrue(RssHub.isRoute("  /github/issue/DIYgod/RSSHub "))
        assertFalse(RssHub.isRoute("//example.com/feed"))
        assertFalse(RssHub.isRoute("/"))
        assertFalse(RssHub.isRoute("https://example.com/feed"))

        assertEquals("https://hub.example", RssHub.normalizeInstance("hub.example/"))
        assertEquals("http://10.0.0.2:1200/rsshub", RssHub.normalizeInstance("http://10.0.0.2:1200/rsshub/?x=1#y"))
        assertNull(RssHub.normalizeInstance("  "))
        assertNull(RssHub.normalizeInstance("ftp://hub.example"))

        assertEquals("https://hub.example/bilibili/user/video/2267573", RssHub.resolve("https://hub.example/", "/bilibili/user/video/2267573"))
        assertNull(RssHub.resolve("", "/bilibili/user/video/2267573"))
        assertNull(RssHub.resolve("https://hub.example", "bilibili"))

        assertEquals("https://new.example/a/b?limit=5", RssHub.replaceInstance("https://hub.example/a/b?limit=5", "https://hub.example", "new.example"))
        assertNull(RssHub.replaceInstance("https://hub.example.org/a", "https://hub.example", "https://new.example"))
        assertNull(RssHub.replaceInstance("https://other.example/a", "https://hub.example", "https://new.example"))
    }

    @Test
    fun changingTheInstanceMovesSubscriptions() = runBlocking {
        val dir: File = Files.createTempDirectory("rsshub").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val db = testFeedsDatabase()
        try {
            val settings = FeedSettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "s.preferences_pb") })
            val repo = FeedRepository(testStore(db), TestClock())
            val changer = RssHubInstanceChanger(settings, repo)

            assertEquals(0, changer.setInstance("https://hub.example"))
            val route = RssHub.resolve(settings.current().rssHubInstance, "/bilibili/user/video/1")!!
            repo.subscribe(candidate(route, emptyList()))
            repo.subscribe(candidate("https://blog.example/feed", emptyList()))

            assertEquals(1, changer.setInstance("https://mirror.example/"))
            assertEquals("https://mirror.example", settings.current().rssHubInstance)
            assertEquals(
                setOf("https://mirror.example/bilibili/user/video/1", "https://blog.example/feed"),
                repo.observeFeeds().first().map { it.feed.url }.toSet(),
            )
            // Clearing the setting leaves feeds alone.
            assertEquals(0, changer.setInstance(""))
            assertEquals("", settings.current().rssHubInstance)
        } finally {
            db.close()
            scope.cancel()
            dir.deleteRecursively()
        }
    }
}

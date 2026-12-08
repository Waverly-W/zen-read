package com.zenread.data.feeds.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class FeedSettingsRepositoryTest {
    private val dir: File = Files.createTempDirectory("feed-settings").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun repository(): FeedSettingsRepository =
        FeedSettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "feed_settings.preferences_pb") })

    @After
    fun tearDown() {
        scope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun defaultsAndWrites() = runBlocking {
        val repo = repository()
        assertEquals(FeedSettings(3, false, 30, 90, 500, ""), repo.current())

        repo.setRefreshIntervalHours(6)
        repo.setRefreshIntervalHours(5) // not offered: ignored
        repo.setWifiOnly(true)
        repo.setSeenRetentionDays(7)
        repo.setUnseenRetentionDays(0) // at least a day
        repo.setMaxItemsPerFeed(200)
        repo.setRssHubInstance(" rsshub.example.com/ ")

        assertEquals(
            FeedSettings(
                refreshIntervalHours = 6,
                wifiOnly = true,
                seenRetentionDays = 7,
                unseenRetentionDays = 1,
                maxItemsPerFeed = 200,
                rssHubInstance = "https://rsshub.example.com",
            ),
            repo.current(),
        )

        repo.setRssHubInstance("")
        assertEquals("", repo.current().rssHubInstance)
    }

    @Test
    fun listSeenAtIsKeptApartFromTheSettings() = runBlocking {
        val repo = repository()
        assertEquals(0L, repo.listSeenAt.first())
        val settings = repo.current()

        repo.setListSeenAt(1_234L)

        assertEquals(1_234L, repo.listSeenAt.first())
        assertEquals(settings, repo.current())
    }
}

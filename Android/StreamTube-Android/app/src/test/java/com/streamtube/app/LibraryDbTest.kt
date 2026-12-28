package com.streamtube.app

import androidx.test.core.app.ApplicationProvider
import com.streamtube.app.data.LibraryRepository
import com.streamtube.app.data.backup.FullBackup
import com.streamtube.app.data.backup.SubscriptionFormats
import com.streamtube.app.data.db.AppDatabase
import com.streamtube.app.data.db.Subscription
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.data.prefs.K
import com.streamtube.app.data.prefs.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Library storage: history, playlists, subscriptions, and a full backup restored into a fresh database. */
@RunWith(RobolectricTestRunner::class)

class LibraryDbTest {
    private val context get() = ApplicationProvider.getApplicationContext<StreamTubeApp>()
    private lateinit var db: AppDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var lib: LibraryRepository

    @Before fun setUp() {
        db = AppDatabase.build(context, inMemory = true)
        settings = context.container.settings
        // Let the app's own start-up work (it writes a SponsorBlock ID) finish on the main looper first.
        awaitSettings { it.sbUserId.isNotBlank() }
        lib = LibraryRepository(db, settings)
    }

    @After fun tearDown() = db.close()

    /** Sets a preference and waits until [SettingsRepository.current] shows it. */
    private suspend fun <T> put(key: androidx.datastore.preferences.core.Preferences.Key<T>, value: T, check: (com.streamtube.app.data.prefs.AppSettings) -> Boolean) {
        settings.set(key, value)
        awaitSettings(check)
    }

    /** The settings StateFlow is collected on the main looper, which a blocked test must pump. */
    private fun awaitSettings(check: (com.streamtube.app.data.prefs.AppSettings) -> Boolean): com.streamtube.app.data.prefs.AppSettings {
        val end = System.currentTimeMillis() + 10_000
        while (!check(settings.current)) {
            check(System.currentTimeMillis() < end) { "settings never updated" }
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        return settings.current
    }

    private fun video(i: Int) = VideoItem("vid$i", "Video $i", "Channel", "https://www.youtube.com/channel/UC$i", durationSec = 60L * i)

    @Test fun systemPlaylistsAreSeeded() = runBlocking {
        val names = db.playlists().summaries().first().associate { it.id to it.name }
        assertEquals("Watch later", names[AppDatabase.WATCH_LATER])
        assertEquals("Liked videos", names[AppDatabase.LIKED])
    }

    @Test fun historyAndResume() = runBlocking {
        put(K.saveWatchHistory, true) { it.saveWatchHistory }
        lib.recordWatch(video(1))
        lib.recordWatch(video(2))
        lib.savePosition("vid2", 42_000)
        assertEquals(listOf("vid2", "vid1"), lib.history.first().map { it.videoId })
        assertEquals(42_000L, lib.resumePosition("vid2"))
        lib.removeFromHistory("vid2")
        assertEquals(listOf("vid1"), lib.history.first().map { it.videoId })
    }

    @Test fun pausedHistoryRecordsNothing() = runBlocking {
        put(K.saveWatchHistory, false) { !it.saveWatchHistory }
        lib.recordWatch(video(9))
        assertTrue(lib.history.first().isEmpty())
        put(K.saveWatchHistory, true) { it.saveWatchHistory }
    }

    @Test fun playlistsAddReorderRemove() = runBlocking {
        val id = lib.createPlaylist("  Mix  ")
        (1..4).forEach { lib.addToPlaylist(id, video(it)) }
        lib.addToPlaylist(id, video(2)) // no duplicate
        assertEquals(listOf("vid1", "vid2", "vid3", "vid4"), db.playlists().videosList(id).map { it.videoId })
        lib.reorderPlaylist(id, listOf("vid3", "vid1", "vid4", "vid2"))
        assertEquals(listOf("vid3", "vid1", "vid4", "vid2"), db.playlists().videosList(id).map { it.videoId })
        lib.removeFromPlaylist(id, "vid4")
        assertEquals(3, db.playlists().videosList(id).size)
        assertEquals("Mix", lib.playlist(id).first()!!.name)
        assertTrue(lib.toggleWatchLater(video(7)))
        assertFalse(lib.toggleWatchLater(video(7)))
        lib.deletePlaylist(id)
        assertEquals(null, lib.playlist(id).first())
    }

    @Test fun subscriptionsImportSkipsDuplicates() = runBlocking {
        val a = Subscription(SubscriptionFormats.channelUrl("UCa"), "UCa", "A", null)
        val b = Subscription(SubscriptionFormats.channelUrl("UCb"), "UCb", "B", null)
        assertEquals(2, lib.importSubscriptions(listOf(a, b)))
        assertEquals(0, lib.importSubscriptions(listOf(a)))
        assertTrue(lib.isSubscribed(a.channelUrl).first())
        lib.unsubscribe(a.channelUrl)
        assertFalse(lib.isSubscribed(a.channelUrl).first())
    }

    @Test fun fullBackupRoundTrip() = runBlocking {
        put(K.saveWatchHistory, true) { it.saveWatchHistory }
        lib.subscribe("https://www.youtube.com/channel/UCx", "X", "https://img/x.jpg")
        lib.recordWatch(video(1))
        val pid = lib.createPlaylist("Road trip")
        lib.addToPlaylist(pid, video(3))
        lib.addToPlaylist(AppDatabase.WATCH_LATER, video(4))
        lib.block("https://www.youtube.com/channel/UCbad", "Bad")
        settings.set(K.accent, 0xFF3EA6FF)
        put(K.blockedKeywords, setOf("drama")) { it.blockedKeywords == setOf("drama") }
        val json = FullBackup.export(db, settings)
        assertEquals(SubscriptionFormats.Format.StreamTube, SubscriptionFormats.detect(json))

        settings.resetAll()
        awaitSettings { it.blockedKeywords.isEmpty() && it.accent == 0xFFFF0033 }
        val fresh = AppDatabase.build(context, inMemory = true)
        try {
            val r = FullBackup.restore(json, fresh, settings)
            assertEquals(1, r.subscriptions)
            assertEquals(1, r.history)
            assertTrue(r.settings)
            assertEquals("X", fresh.subscriptions().list().single().name)
            assertEquals("vid1", fresh.history().recent(10).single().videoId)
            val road = fresh.playlists().userPlaylists().single { it.name == "Road trip" }
            assertEquals(listOf("vid3"), fresh.playlists().videosList(road.id).map { it.videoId })
            assertEquals(listOf("vid4"), fresh.playlists().videosList(AppDatabase.WATCH_LATER).map { it.videoId })
            assertEquals("Bad", fresh.misc().blocked().first().single().name)
            val restored = awaitSettings { it.accent == 0xFF3EA6FF }
            assertEquals(setOf("drama"), restored.blockedKeywords)
        } finally {
            fresh.close()
            settings.resetAll()
        }
    }

    @Test
    fun aBackupWithWrongSettingTypesKeepsTheAppStartable() = runBlocking {
        val settings = com.streamtube.app.data.prefs.SettingsRepository(context, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
        settings.restore(mapOf("theme" to 1, "amoled" to "yes", "default_speed" to 0f, "speed:abc" to "fast", "grid_columns" to 100_000, "region" to "DE"))
        val s = settings.settings.first { it.region == "DE" }
        val d = com.streamtube.app.data.prefs.AppSettings()
        assertEquals(d.theme, s.theme)
        assertEquals(d.amoled, s.amoled)
        assertEquals(d.defaultSpeed, s.defaultSpeed)
        assertEquals(d.gridColumns, s.gridColumns)
        assertEquals(null, settings.channelSpeed("abc"))
        // already stored by an earlier version: skipped when read
        settings.set(androidx.datastore.preferences.core.intPreferencesKey("theme"), 1)
        settings.set(K.region, "FR")
        assertEquals(d.theme, settings.settings.first { it.region == "FR" }.theme)
        settings.resetAll()
    }
}

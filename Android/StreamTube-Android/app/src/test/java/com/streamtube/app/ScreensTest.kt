package com.streamtube.app

import androidx.compose.ui.test.hasClickAction
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import coil3.request.allowHardware
import coil3.request.crossfade
import com.streamtube.app.data.db.AppDatabase
import com.streamtube.app.data.db.DownloadEntity
import com.streamtube.app.data.innertube.SearchFilters
import com.streamtube.app.data.model.ChannelItem
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.data.prefs.K
import com.streamtube.app.ui.ActivityHooks
import com.streamtube.app.ui.AppActions
import com.streamtube.app.ui.LocalActions
import com.streamtube.app.ui.LocalContainer
import com.streamtube.app.ui.LocalSettings
import com.streamtube.app.ui.StreamTubeRoot
import com.streamtube.app.ui.components.Chip
import com.streamtube.app.ui.components.MainTopBar
import com.streamtube.app.ui.components.VideoCard
import com.streamtube.app.ui.rememberFocusRingIndication
import com.streamtube.app.ui.screens.channel.ChannelScreen
import com.streamtube.app.ui.screens.downloads.DownloadsScreen
import com.streamtube.app.ui.screens.library.ChannelsScreen
import com.streamtube.app.ui.screens.library.HistoryScreen
import com.streamtube.app.ui.screens.library.LibraryScreen
import com.streamtube.app.ui.screens.library.LocalPlaylistScreen
import com.streamtube.app.ui.screens.playlist.PlaylistScreen
import com.streamtube.app.ui.screens.search.FiltersSheet
import com.streamtube.app.ui.screens.search.SearchResultGrid
import com.streamtube.app.ui.screens.search.SearchScreen
import com.streamtube.app.data.update.UpdateState
import com.streamtube.app.ui.screens.settings.UpdateStatusRow
import com.streamtube.app.ui.screens.settings.SettingsScreen
import com.streamtube.app.ui.theme.StreamTubeTheme
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric's native graphics caches its JNI class table on first use; if that first use is
 * an image decode on a background thread (Coil), the lookup fails and the JVM aborts. Decoding
 * one image on the test's main thread first sets the table up correctly.
 */
internal fun warmUpNativeGraphics() {
    val bmp = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
    val out = java.io.ByteArrayOutputStream()
    bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
    android.graphics.BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
    android.graphics.BitmapFactory.decodeStream(java.io.ByteArrayInputStream(out.toByteArray()))
    java.nio.ByteBuffer.allocateDirect(64).asFloatBuffer()
    // Hardware bitmaps don't exist under Robolectric: decode thumbnails into normal bitmaps.
    val app = ApplicationProvider.getApplicationContext<StreamTubeApp>()
    coil3.SingletonImageLoader.setUnsafe(
        app.newImageLoader(app).newBuilder().allowHardware(false).crossfade(false)
            .decoderCoroutineContext(kotlinx.coroutines.Dispatchers.Main).build()
    )
}

/**
 * Screens that wait for YouTube content need the live service and a reliable network, so PR CI
 * skips them. Run the whole Android test task with `-PliveScreens=true` (or dispatch the Android
 * workflow with "live screens" enabled) to exercise them.
 */
internal fun assumeLiveScreens() {
    org.junit.Assume.assumeTrue(
        "Live YouTube screens are disabled; run with -PliveScreens=true",
        System.getProperty("streamtube.liveScreens") == "true",
    )
}

private const val PHONE_DARK = "w411dp-h891dp-normal-long-notround-port-night-420dpi-keyshidden-nonav"
private const val PHONE_LIGHT = "w411dp-h891dp-normal-long-notround-port-notnight-420dpi-keyshidden-nonav"
private const val TV_LIGHT = "w1280dp-h720dp-normal-long-notround-land-notnight-420dpi-keyshidden-nonav"

/**
 * Renders real screens with Robolectric's native graphics and saves screenshots to
 * app/screenshots/ for review. Screens that show YouTube content load it live.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_DARK)
class ScreensTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val c get() = ApplicationProvider.getApplicationContext<StreamTubeApp>().container
    private val opened = mutableListOf<String>()

    @org.junit.Before fun warmUp() = warmUpNativeGraphics()

    private val actions = object : AppActions {
        override fun playVideo(video: VideoItem, queue: List<VideoItem>?, queueTitle: String?, startMs: Long?) { opened += "play:${video.id}" }
        override fun playOffline(video: VideoItem, uri: Uri) { opened += "offline:${video.id}" }
        override fun openShort(video: VideoItem, list: List<VideoItem>) { opened += "short:${video.id}" }
        override fun openChannel(url: String, name: String?) { opened += "channel:$url" }
        override fun openPlaylist(url: String) { opened += "playlist:$url" }
        override fun openLocalPlaylist(id: Long) { opened += "local:$id" }
        override fun openSearch(query: String?) { opened += "search:$query" }
        override fun openSettings(category: String?) { opened += "settings:$category" }
        override fun openHistory() { opened += "history" }
        override fun openAccount() { opened += "account" }
        override fun openDownloads() { opened += "downloads" }
        override fun openSubscriptionsManager() { opened += "subs" }
        override fun showVideoMenu(video: VideoItem, playlistId: Long?, fromHistory: Boolean) { opened += "menu:${video.id}" }
        override fun share(title: String, url: String) {}
        override fun openUrl(url: String) {}
        override fun toast(message: String, actionLabel: String?, action: (() -> Unit)?) { opened += "toast:$message" }
        override fun back() { opened += "back" }
        override fun handleLink(url: String) = false
    }

    private val hooks = object : ActivityHooks {
        override val isInPictureInPicture = false
        override fun setFullscreen(on: Boolean, portraitVideo: Boolean) {}
        override fun ensureMediaSession() {}
    }

    private fun host(content: @Composable () -> Unit) = compose.setContent {
        val s by c.settings.settings.collectAsState()
        StreamTubeTheme(s) {
            CompositionLocalProvider(LocalContainer provides c, LocalSettings provides s, LocalActions provides actions) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() }
            }
        }
    }

    @Test fun checkingForUpdatesDoesNotMoveTheNextSetting() {
        val status = mutableStateOf<UpdateState>(UpdateState.UpToDate)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(320.dp)) {
                    UpdateStatusRow(status.value, onCheck = { status.value = UpdateState.Checking }, onUpdate = {})
                    androidx.compose.material3.Text("Next setting")
                }
            }
        }
        fun nextTop() = compose.onNode(hasText("Next setting")).fetchSemanticsNode().boundsInRoot.top
        val before = nextTop()
        compose.onNode(hasText("Check")).performClick()
        compose.onNode(hasText("Checking…")).assertExists()
        org.junit.Assert.assertEquals(before, nextTop(), 0.5f)
        compose.runOnIdle { status.value = UpdateState.UpToDate }
        org.junit.Assert.assertEquals(before, nextTop(), 0.5f)
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/$name.png")
    }

    /** Waits for live content, polling the semantics tree. */
    private fun waitFor(timeoutMs: Long = 90_000, waitingFor: String, what: SemanticsNodeInteractionsProvider.() -> Boolean) {
        try {
            compose.waitUntil(timeoutMs) {
                // Coroutines on the main dispatcher run when the paused main looper is idled.
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                runCatching { compose.what() }.getOrDefault(false)
            }
        } catch (timeout: ComposeTimeoutException) {
            // A live test failure is otherwise just a timeout: show what was on screen instead.
            val screen = runCatching { compose.onRoot().printToString(maxDepth = 20) }
                .getOrElse { "Could not read the semantics tree: $it" }
            throw AssertionError("Timed out after $timeoutMs ms waiting for $waitingFor. Screen:\n${screen.take(6000)}", timeout)
        }
    }

    private fun exists(text: String, substring: Boolean = true) =
        compose.onAllNodes(hasText(text, substring = substring, ignoreCase = true)).fetchSemanticsNodes().isNotEmpty()

    /** Lets network images arrive before a screenshot. */
    private fun settle(ms: Long = 4_000) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            compose.mainClock.advanceTimeBy(100)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            Thread.sleep(100)
        }
        compose.waitForIdle()
    }

    private fun seedLibrary() = runBlocking {
        c.settings.set(K.saveWatchHistory, true)
        val ids = listOf("dQw4w9WgXcQ" to "Rick Astley - Never Gonna Give You Up (Official Video)", "jNQXAC9IVRw" to "Me at the zoo",
            "9bZkp7q19f0" to "PSY - GANGNAM STYLE(강남스타일) M/V", "kJQP7kiw5Fk" to "Luis Fonsi - Despacito ft. Daddy Yankee")
        ids.forEachIndexed { i, (id, title) ->
            val v = VideoItem(id, title, channelName = listOf("Rick Astley", "jawed", "officialpsy", "Luis Fonsi")[i], durationSec = 200L + i * 37)
            c.db.history().upsert(com.streamtube.app.data.db.HistoryEntry(v.id, v.title, v.channelName, v.channelUrl, v.thumbnail, v.durationSec,
                watchedAt = System.currentTimeMillis() - i * 30L * 3_600_000, positionMs = (v.durationSec * 1000 * (i + 1)) / 6))
            c.library.addToPlaylist(AppDatabase.WATCH_LATER, v)
            if (i % 2 == 0) c.library.setLiked(v, true)
        }
        val mix = c.library.createPlaylist("Road trip")
        ids.reversed().forEach { (id, title) -> c.library.addToPlaylist(mix, VideoItem(id, title, "Various", durationSec = 240)) }
        listOf("UCBJycsmduvYEL83R_U4JriQ" to "Marques Brownlee", "UCXuqSBlHAE6Xw-yeJA0Tunw" to "Linus Tech Tips", "UCsBjURrPoezykLs9EqgamOA" to "Fireship")
            .forEach { (id, name) -> c.library.subscribe("https://www.youtube.com/channel/$id", name, null) }
    }

    @Test
    @Config(qualifiers = "ru-rRU-w411dp-h891dp-port")
    fun russianNavigation() {
        compose.setContent { StreamTubeRoot(c, hooks, emptyFlow(), emptyFlow(), emptyFlow()) }
        compose.onAllNodes(hasContentDescription("Подписки")).onFirst().assertExists()
        compose.onNode(hasText("Все")).assertExists()
        compose.onNode(hasText("Недавние загрузки")).assertExists()
        compose.onNode(hasContentDescription("Настройки")).performClick()
        compose.onNode(hasText("Общие")).assertExists()
        compose.onNode(hasSetTextAction()).performTextInput("устройства")
        compose.onNode(hasText("Язык контента YouTube")).assertExists()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-port")
    fun englishNavigation() {
        compose.setContent { StreamTubeRoot(c, hooks, emptyFlow(), emptyFlow(), emptyFlow()) }
        compose.onAllNodes(hasContentDescription("Subscriptions")).onFirst().assertExists()
    }

    @Test
    fun topBarConsumesTouchesOverTheFeed() {
        var feedClicks = 0
        host {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().clickable { feedClicks++ })
                MainTopBar()
            }
        }
        compose.onNodeWithText("Stream Tube").performTouchInput { click() }
        compose.waitForIdle()
        org.junit.Assert.assertEquals(0, feedClicks)
        compose.onNodeWithContentDescription("Search").performClick()
        org.junit.Assert.assertEquals("search:null", opened.last())
        // a finger rarely stays still during a tap
        val before = opened.size
        compose.onNodeWithContentDescription("Search").performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(3f, 2f))
            moveBy(androidx.compose.ui.geometry.Offset(2f, 1f))
            up()
        }
        compose.waitForIdle()
        org.junit.Assert.assertEquals(before + 1, opened.size)
    }

    @Test
    fun onlyAPullFromTheTopRefreshes() {
        var refreshes = 0
        val list = androidx.compose.foundation.lazy.LazyListState(firstVisibleItemIndex = 3)
        host {
            com.streamtube.app.ui.components.RefreshBox(false, { refreshes++ }, 0.dp, Modifier.fillMaxSize().testTag("feed")) {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize(), list) {
                    items(30) { Box(Modifier.fillMaxWidth().height(100.dp)) }
                }
            }
        }
        fun pull() {
            compose.onNodeWithTag("feed").performTouchInput {
                down(androidx.compose.ui.geometry.Offset(centerX, height * 0.05f))
                repeat(20) { moveBy(androidx.compose.ui.geometry.Offset(0f, height * 0.045f)) }
                up()
            }
            compose.waitForIdle()
        }
        pull()
        org.junit.Assert.assertEquals(0, list.firstVisibleItemIndex)
        org.junit.Assert.assertEquals(0, list.firstVisibleItemScrollOffset)
        org.junit.Assert.assertEquals(0, refreshes)
        pull()
        org.junit.Assert.assertEquals(1, refreshes)
    }

    @Test
    fun panelsKeepTouchesFromThePageUnderThem() {
        var played = 0
        host {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().clickable { played++ })
                com.streamtube.app.ui.screens.watch.PanelScaffold("Comments", onClose = {}) { Box(Modifier.fillMaxSize().testTag("empty")) }
            }
        }
        compose.onNodeWithTag("empty").performTouchInput { click(bottomCenter - androidx.compose.ui.geometry.Offset(0f, 5f)) }
        compose.waitForIdle()
        org.junit.Assert.assertEquals(0, played)
    }

    @Test
    fun pullingUpFromTheSeekbarStartsPreciseSeeking() {
        var scrub: Long? = null
        var sought = -1L
        var pulled = 0
        var moved = 0f
        host {
            var at by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Long?>(null) }
            Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                com.streamtube.app.ui.screens.watch.Seekbar(
                    0, 0, 100_000, emptyList(), emptyList(), showThumb = true, scrubMs = at,
                    onScrub = { at = it; scrub = it }, onSeek = { sought = it },
                    onPullUp = { pulled++ }, onFineDrag = { moved += it }, modifier = Modifier.testTag("bar"),
                )
            }
        }
        val bar = compose.onNodeWithTag("bar")
        fun o(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(x, y)
        bar.performTouchInput { down(o(width * 0.2f, centerY)); moveTo(o(width * 0.4f, centerY)); moveTo(o(width * 0.5f, centerY)); up() }
        compose.waitForIdle()
        org.junit.Assert.assertEquals(50_000.0, sought.toDouble(), 500.0)
        org.junit.Assert.assertEquals(null, scrub)

        sought = -1
        bar.performTouchInput {
            down(o(width * 0.2f, centerY)); moveTo(o(width * 0.5f, centerY))
            moveTo(o(width * 0.5f, centerY - 60.dp.toPx())); moveTo(o(width * 0.5f + 30f, centerY - 60.dp.toPx())); up()
        }
        compose.waitForIdle()
        org.junit.Assert.assertEquals(1, pulled)
        org.junit.Assert.assertEquals(30f, moved, 0.5f)
        org.junit.Assert.assertEquals(-1L, sought)
        org.junit.Assert.assertEquals(50_000.0, scrub!!.toDouble(), 500.0)
    }

    @Test
    fun shortsRemembersThePageItWasOn() {
        val list = (0 until 10).map { VideoItem("short$it", "Short $it", durationSec = 30) }
        val vm = com.streamtube.app.ui.screens.shorts.ShortsViewModel(c, com.streamtube.app.ui.ShortsSession(list, 1))
        vm.extendFrom(4)
        org.junit.Assert.assertEquals(4, vm.page)
    }

    @Test fun settingsPages() {
        host { SettingsScreen(null) }
        shot("settings_root")
        compose.onNode(hasSetTextAction()).performTextInput("skip")
        shot("settings_search")
    }

    @Test
    @Config(qualifiers = "ru-rRU-w411dp-h891dp-port")
    fun generalThemePickerStoresTheStableValueInRussian() {
        runBlocking { c.settings.set(K.theme, "system") }
        host { SettingsScreen("general") }
        compose.onNode(hasText("Оформление")).assertExists()
        compose.onNode(hasText("Как в системе")).assertExists()
        compose.onNode(hasText("Тема")).performClick()
        compose.onNode(hasText("Тёмная") and hasClickAction()).performClick()
        waitFor(10_000, "the theme setting") { c.settings.settings.value.theme == "dark" }
    }

    @Test
    @Config(qualifiers = "ru-rRU-w411dp-h891dp-port")
    fun settingsSearchMatchesTranslatedGroupAndColumnOption() {
        host { SettingsScreen(null) }
        compose.onNode(hasSetTextAction()).performTextInput("компоновка 3 столбца")
        compose.onNode(hasText("Общие")).assertExists()
        compose.onNode(hasText("Количество столбцов")).performClick()
        compose.onNode(hasText("1 столбец") and hasClickAction()).assertExists()
        compose.onNode(hasText("3 столбца") and hasClickAction()).performClick()
        waitFor(10_000, "the grid columns setting") { c.settings.settings.value.gridColumns == 3 }
    }

    @Test fun settingsSponsorBlock() { host { SettingsScreen("sponsorblock") }; settle(3000); shot("settings_sponsorblock") }
    @Test fun settingsPlayer() { host { SettingsScreen("player") }; shot("settings_player") }
    /** Exactly one launcher icon at a time, and it opens the app. */
    @Test fun launcherIconFollowsTheAccent() {
        val app = compose.activity.applicationContext
        val launcher = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER).setPackage(app.packageName)
        fun shown() = app.packageManager.queryIntentActivities(launcher, 0).map { it.activityInfo.name.substringAfterLast('.') }.filter { it == "MainActivity" || it.startsWith("Icon") }
        org.junit.Assert.assertEquals(listOf("MainActivity"), shown())
        com.streamtube.app.AppIcon.applyLauncher(app, 0xFF3EA6FF)
        org.junit.Assert.assertEquals(listOf("IconBlue"), shown())
        com.streamtube.app.AppIcon.applyLauncher(app, 0xFFFF0033)
        org.junit.Assert.assertEquals(listOf("IconRed"), shown())
        com.streamtube.app.AppIcon.applyLauncher(app, 0xFFF0307E)
        org.junit.Assert.assertEquals(listOf("MainActivity"), shown())
    }

    @Test fun settingsGeneral() { host { SettingsScreen("general") }; shot("settings_general") }
    @Test fun settingsBackup() { host { SettingsScreen("backup") }; shot("settings_backup") }

    @Test
    fun settingsHidesExtraPlayerButtons() {
        host { SettingsScreen(null) }
        compose.onNode(hasSetTextAction()).performTextInput("Hide extra player buttons")
        compose.onAllNodes(hasText("Hide extra player buttons") and hasClickAction()).onLast().performClick()
        waitFor(10_000, "the hide player actions setting") { c.settings.settings.value.hidePlayerActions }
        runBlocking { c.settings.set(K.hidePlayerActions, false) }
        waitFor(10_000, "the setting reset") { !c.settings.settings.value.hidePlayerActions }
    }

    @Test
    fun extraPlayerButtonsAreHiddenWhenSettingIsOn() {
        runBlocking { c.settings.set(K.hidePlayerActions, true) }
        waitFor(10_000, "the hide player actions setting") { c.settings.settings.value.hidePlayerActions }
        host {
            com.streamtube.app.ui.screens.watch.FullscreenActions(
                com.streamtube.app.ui.screens.watch.WatchViewModel(c), c.player.state.value, {}, {},
            )
        }
        compose.waitForIdle()
        org.junit.Assert.assertEquals(0, compose.onAllNodes(hasText("Like")).fetchSemanticsNodes().size)
        org.junit.Assert.assertEquals(0, compose.onAllNodes(hasText("Dislike")).fetchSemanticsNodes().size)
        runBlocking { c.settings.set(K.hidePlayerActions, false) }
    }

    @Test
    fun settingsControlsTimeoutShowsTwoSeconds() {
        host { SettingsScreen(null) }
        compose.onNode(hasSetTextAction()).performTextInput("Hide controls after")
        compose.onAllNodes(hasText("Hide controls after") and hasClickAction()).onLast().performClick()
        settle(600)
        compose.onNode(hasText("2 seconds") and hasClickAction()).performClick()
        waitFor(10_000, "the controls timeout setting") { c.settings.settings.value.controlsTimeoutSec == 2 }
        compose.onNode(hasText("2 seconds")).assertExists()
    }

    @Test
    fun settingsDoubleTapSeekShowsFiveSeconds() {
        host { SettingsScreen(null) }
        compose.onNode(hasSetTextAction()).performTextInput("Double-tap to seek")
        compose.onAllNodes(hasText("Double-tap to seek") and hasClickAction()).onLast().performClick()
        settle(600)
        compose.onNode(hasText("5 seconds") and hasClickAction()).performClick()
        waitFor(10_000, "the double-tap seek setting") { c.settings.settings.value.doubleTapSeekSec == 5 }
        compose.onNode(hasText("5 seconds")).assertExists()
    }

    fun settingsCaptionAlignmentCanBeChanged() {
        host { SettingsScreen("captions") }
        compose.onNode(hasText("Caption alignment")).performClick()
        settle(600)
        compose.onNode(hasText("Left") and hasClickAction()).performClick()
        waitFor(10_000, "the caption alignment setting") { c.settings.settings.value.captionAlign == "left" }
        runBlocking { c.settings.set(K.captionAlign, "center") }
        waitFor(10_000, "the setting reset") { c.settings.settings.value.captionAlign == "center" }
    }

    @Test fun settingsChoiceDialog() {
        host { SettingsScreen("player") }
        compose.onNode(hasText("Preferred codec")).performClick()
        settle(600)
        shot("settings_codec_dialog")
        // Picking from the dropdown stores the setting and the row shows the new value.
        compose.onNode(hasText("VP9") and hasClickAction()).performClick()
        settle(600)
        compose.waitUntil(10_000) { c.settings.settings.value.preferredCodec == "vp9" }
        compose.onNode(hasText("VP9")).assertExists()

        compose.onNode(hasText("Default speed")).performClick()
        settle(600)
        shot("settings_speed_dropdown")
        compose.onNode(hasText("1.5x") and hasClickAction()).performClick()
        settle(600)
        compose.waitUntil(10_000) { c.settings.settings.value.defaultSpeed == 1.5f }
        compose.onNode(hasText("1.5x")).assertExists()
    }

    @Test fun library() {
        seedLibrary()
        host { LibraryScreen() }
        settle()
        shot("library")
    }

    @Test
    @Config(qualifiers = "ru-rRU-w411dp-h891dp-port")
    fun libraryRussian() {
        seedLibrary()
        host { LibraryScreen() }
        settle(1000)
        compose.onAllNodes(hasText("История")).onFirst().assertExists()
        compose.onNodeWithText("Плейлисты").assertExists()
        compose.onAllNodes(hasText("Посмотреть позже")).onFirst().assertExists()
        compose.onAllNodes(hasText("Понравившиеся видео")).onFirst().assertExists()
        compose.onNodeWithText("Вы не вошли в аккаунт").assertExists()
    }

    @Test
    @Config(qualifiers = "ru-rRU-w411dp-h891dp-port")
    fun localPlaylistRussian() {
        seedLibrary()
        host { LocalPlaylistScreen(AppDatabase.WATCH_LATER) }
        settle(1000)
        compose.onAllNodes(hasText("Посмотреть позже")).onFirst().assertExists()
        compose.onAllNodes(hasText("Приватный", substring = true)).onFirst().assertExists()
    }

    @Test fun history() {
        seedLibrary()
        host { HistoryScreen() }
        settle()
        shot("history")
    }

    @Test fun localPlaylist() {
        seedLibrary()
        host { LocalPlaylistScreen(AppDatabase.WATCH_LATER) }
        settle()
        shot("watch_later")
    }

    @Test fun subscriptionsManager() {
        seedLibrary()
        host { ChannelsScreen() }
        settle(1000)
        shot("channels")
    }

    @Test fun downloads() {
        runBlocking {
            val base = DownloadEntity(videoId = "dQw4w9WgXcQ", title = "Rick Astley - Never Gonna Give You Up", channelName = "Rick Astley",
                thumbnail = VideoItem.thumbnailFor("dQw4w9WgXcQ"), durationSec = 213, audioOnly = false, qualityLabel = "1080p", status = DownloadEntity.DONE, progress = 1f, totalBytes = 52_000_000)
            c.db.downloads().insert(base)
            c.db.downloads().insert(base.copy(videoId = "jNQXAC9IVRw", title = "Me at the zoo", channelName = "jawed", thumbnail = VideoItem.thumbnailFor("jNQXAC9IVRw"), status = DownloadEntity.RUNNING, progress = 0.42f, totalBytes = 4_100_000))
            c.db.downloads().insert(base.copy(videoId = "kJQP7kiw5Fk", title = "Luis Fonsi - Despacito", channelName = "Luis Fonsi", thumbnail = VideoItem.thumbnailFor("kJQP7kiw5Fk"), audioOnly = true, qualityLabel = "Audio", status = DownloadEntity.FAILED, error = "Network lost. Tap to retry."))
        }
        host { DownloadsScreen() }
        settle()
        shot("downloads")
    }

    @Test fun searchFromKeyboardShowsResults() {
        host { SearchScreen(null) }
        val input = compose.onNode(hasSetTextAction())
        input.performTextInput("jojolion")
        input.performImeAction()
        compose.onNode(hasContentDescription("Search filters")).assertExists()
    }

    @Test fun searchFromSuggestionKeepsSelectedQuery() {
        runBlocking { c.library.addSearch("jojolion ending") }
        host { SearchScreen(null) }
        val input = compose.onNode(hasSetTextAction())
        input.performTextInput("jojo")
        compose.onNode(hasText("jojolion ending")).performClick()
        compose.onNode(hasContentDescription("Search filters")).assertExists()
        compose.onNode(hasSetTextAction() and hasText("jojolion ending")).assertExists()
    }

    @Test fun searchLive() {
        assumeLiveScreens()
        host { SearchScreen("lofi hip hop") }
        waitFor(waitingFor = "search results") { exists(" views") || exists("subscribers") }
        settle(6000)
        shot("search_results")
    }

    @Test fun channelLive() {
        assumeLiveScreens()
        host { ChannelScreen("https://www.youtube.com/channel/UCBJycsmduvYEL83R_U4JriQ", "Marques Brownlee") }
        waitFor(waitingFor = "channel sections") { exists("sections") }
        settle(6000)
        shot("channel")
    }

    @Test fun playlistLive() {
        assumeLiveScreens()
        host { PlaylistScreen("https://www.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI") }
        waitFor(waitingFor = "the playlist") { exists("Play all") }
        settle(6000)
        shot("playlist")
    }

    @Test fun accountSignedOut() {
        host { com.streamtube.app.ui.screens.account.AccountScreen(onWebSignIn = { opened += "web-sign-in" }) }
        settle(800)
        shot("account_signed_out")
        compose.onNode(hasText("Sign in with Google")).performClick()
        assert("web-sign-in" in opened)
    }

    /** The TV sign-in asks Google for a real code (nothing is approved, so nothing is stored). */
    @Test fun accountCodeLive() {
        assumeLiveScreens()
        host { com.streamtube.app.ui.screens.account.AccountScreen(onWebSignIn = {}) }
        compose.onNode(hasText("Sign in with a code")).performClick()
        waitFor(60_000, "the YouTube sign-in code") { exists("youtube.com/activate") && exists("Waiting for you to approve") }
        settle(1000)
        shot("account_code")
        assert(c.account.tv.value == null)
    }

    @Test fun commentsLive() {
        assumeLiveScreens()
        val ctrl = com.streamtube.app.ui.screens.comments.CommentsController(kotlinx.coroutines.MainScope(), c, "dQw4w9WgXcQ")
        host {
            com.streamtube.app.ui.screens.comments.CommentsSection(
                ctrl, onLink = {}, progress = kotlinx.coroutines.flow.MutableStateFlow(com.streamtube.app.player.Progress(positionMs = 120_000)), onSeek = {},
            )
        }
        waitFor(waitingFor = "comments") { ctrl.state.value.items.isNotEmpty() }
        settle(4000)
        shot("comments_top")
        assert(exists("Sign in to add a comment"))
        compose.onNode(hasText("Newest")).performClick()
        waitFor(waitingFor = "comments sorted by newest") { ctrl.state.value.sort == com.streamtube.app.ui.screens.comments.CommentSort.Newest && ctrl.state.value.items.isNotEmpty() && !ctrl.state.value.loading }
        settle(3000)
        shot("comments_newest")
        compose.onNode(hasText("Timed")).performClick()
        waitFor(waitingFor = "timed comments") { !ctrl.state.value.timedLoading }
        settle(2000)
        shot("comments_timed")
        val firstReplies = ctrl.state.value.items.firstOrNull { it.repliesToken != null }
        if (firstReplies != null) {
            ctrl.loadReplies(firstReplies)
            waitFor(waitingFor = "comment replies") { ctrl.replies.value[firstReplies.id]?.items?.isNotEmpty() == true }
        }
    }

    /** The sheet itself needs no network: applying it must return the selected filters. */
    @Test fun searchFiltersSheet() {
        var applied: SearchFilters? = null
        host { FiltersSheet(SearchFilters(), onDismiss = {}) { applied = it } }
        settle(1000)
        compose.onNode(hasText("This week")).performClick()
        shot("search_filters")
        compose.onNode(hasText("Apply")).performClick()
        compose.waitUntil(5_000) { applied != null }
        assert(applied?.date == 3) { "Applying the sheet should request This week, got $applied" }
    }

    @Test
    @Config(qualifiers = "ru-rRU-w411dp-h891dp-port")
    fun feedCardFormatsEnglishMetadataInRussian() {
        val video = VideoItem("fixture", "Original title", thumbnail = "", viewCount = 22, uploadedText = "5 days ago")
        host { com.streamtube.app.ui.components.VideoCard(video) }
        compose.onNode(hasText("Original title")).assertExists()
        compose.onNode(hasText("22 просмотра • 5 дней назад")).assertExists()
    }

    @Test fun shortsLive() {
        assumeLiveScreens()
        host { com.streamtube.app.ui.screens.shorts.ShortsScreen(session = null) }
        waitFor(90_000, "a Short") { exists("Comments") || exists("Couldn't") }
        settle(5000)
        shot("shorts")
        assert(!exists("Couldn't")) { "Shorts failed to load" }
        assert(!exists("Something went wrong")) { "A Short failed to open" }
    }

    /** Clickables only take focus for keyboards and remotes, never for a finger on the screen. */
    private val remoteInput = object : InputModeManager {
        override val inputMode = InputMode.Keyboard
        override fun requestInputMode(inputMode: InputMode) = true
    }

    /**
     * The box in which the focus ring's accent colour is drawn around a node, or null when nothing
     * draws a ring there. Only the surroundings of the node are searched, so an accent elsewhere on
     * the screen doesn't count.
     */
    @OptIn(ExperimentalRoborazziApi::class)
    private fun ringBounds(node: SemanticsNodeInteraction, accent: Color): Rect? {
        val bounds = node.fetchSemanticsNode().boundsInRoot
        val margin = (24.dp.value * compose.density.density).toInt()
        val file = java.io.File.createTempFile("focus-ring", ".png").apply { deleteOnExit() }
        compose.onRoot().captureRoboImage(file, RoborazziOptions(taskType = RoborazziTaskType.Record))
        val image = android.graphics.BitmapFactory.decodeFile(file.absolutePath) ?: return null
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        val accentRgb = accent.toArgb() and 0xFFFFFF
        var left = image.width
        var top = image.height
        var right = -1
        var bottom = -1
        val x0 = (bounds.left - margin).toInt().coerceAtLeast(0)
        val x1 = (bounds.right + margin).toInt().coerceAtMost(image.width)
        val y0 = (bounds.top - margin).toInt().coerceAtLeast(0)
        val y1 = (bounds.bottom + margin).toInt().coerceAtMost(image.height)
        for (y in y0 until y1) {
            for (x in x0 until x1) {
                if ((pixels[y * image.width + x] and 0xFFFFFF) == accentRgb) {
                    left = minOf(left, x)
                    top = minOf(top, y)
                    right = maxOf(right, x)
                    bottom = maxOf(bottom, y)
                }
            }
        }
        return if (right < 0) null else Rect(left.toFloat(), top.toFloat(), right + 1f, bottom + 1f)
    }

    /** D-pad focus must be obvious from a couch, including on the light theme (#547). */
    @Test
    @Config(qualifiers = TV_LIGHT)
    fun tvFocusRing() {
        var accent = Color.Unspecified
        val video = VideoItem("focus000001", "Focus ring on the living room TV", channelName = "Stream Tube", channelAvatar = "", thumbnail = "")
        host {
            accent = MaterialTheme.colorScheme.primary
            CompositionLocalProvider(LocalInputModeManager provides remoteInput) {
                Column(Modifier.fillMaxSize().padding(24.dp)) {
                    Chip("Chip", false) {}
                    Spacer(Modifier.height(40.dp))
                    VideoCard(video, Modifier.width(300.dp).testTag("tv-focus-card"))
                }
            }
        }
        val density = compose.density.density
        val card = compose.onNodeWithTag("tv-focus-card")
        card.requestFocus()
        settle(600)
        shot("tv_focus_ring_card")
        val cardRing = ringBounds(card, accent) ?: throw AssertionError("A focused card draws no focus ring")
        val cardBounds = card.fetchSemanticsNode().boundsInRoot
        assert(kotlin.math.abs(cardRing.width - cardBounds.width) < 2f * density && kotlin.math.abs(cardRing.height - cardBounds.height) < 2f * density) {
            "The focus ring does not surround the card: $cardRing vs $cardBounds"
        }

        val chip = compose.onNodeWithText("Chip")
        chip.requestFocus()
        settle(600)
        shot("tv_focus_ring_chip")
        val chipRing = ringBounds(chip, accent) ?: throw AssertionError("A focused chip draws no focus ring")
        val chipBounds = chip.fetchSemanticsNode().boundsInRoot
        // Material reserves a 48dp touch target around the small chip; the ring follows the chip itself.
        assert(chipBounds.height < 46f * density) { "The chip fills its touch target, so this check can't tell the two apart" }
        assert(kotlin.math.abs(chipRing.height - chipBounds.height) < 2f * density && kotlin.math.abs(chipRing.width - chipBounds.width) < 2f * density) {
            "The focus ring follows the touch target around the chip instead of the chip: $chipRing vs $chipBounds"
        }
    }

    /** The ring must come back after the indication is recreated while a result is focused (#547). */
    @Test
    @Config(qualifiers = TV_LIGHT)
    fun tvFocusRingAfterIndicationRecreated() {
        var accent = Color.Unspecified
        var alternative by mutableStateOf(false)
        host {
            accent = MaterialTheme.colorScheme.primary
            CompositionLocalProvider(
                LocalInputModeManager provides remoteInput,
                LocalIndication provides if (alternative) rememberFocusRingIndication(CircleShape) else rememberFocusRingIndication(),
            ) {
                Column(Modifier.fillMaxSize().padding(24.dp)) {
                    Text("First target", Modifier.testTag("ring-first").clickable {})
                    Spacer(Modifier.height(40.dp))
                    Text("Second target", Modifier.testTag("ring-second").clickable {})
                }
            }
        }
        val first = compose.onNodeWithTag("ring-first")
        val second = compose.onNodeWithTag("ring-second")
        first.requestFocus()
        settle(600)
        assert(ringBounds(first, accent) != null) { "The focused control draws no focus ring" }

        // A new indication node has no focus history. The Unfocus it did not see when the focus
        // left must not swallow the next Focus, or the ring stays invisible on the way back.
        alternative = true
        compose.waitForIdle()
        second.requestFocus()
        settle(300)
        first.requestFocus()
        settle(600)
        assert(ringBounds(first, accent) != null) { "The focus ring did not come back after the indication was recreated" }
    }

    /** The remote reaches the result grid from the top of the search screen and opens a result (#547). */
    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = TV_LIGHT)
    fun tvDpadMovesThroughResults() {
        val videos = (1..6).map {
            VideoItem("grid00000$it", "Grid video $it", channelName = "Channel $it", channelAvatar = "", thumbnail = "")
        }
        host {
            CompositionLocalProvider(LocalInputModeManager provides remoteInput) {
                Column(Modifier.fillMaxSize()) {
                    // The submitted search screen: the field is not focused, as after an IME search.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = {}) { Text("Back") }
                        BasicTextField(value = "", onValueChange = {}, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row {
                        Chip("All", true) {}
                        Spacer(Modifier.width(12.dp))
                        Chip("Videos", false) {}
                    }
                    SearchResultGrid(videos, emptyMap(), modifier = Modifier.weight(1f))
                }
            }
        }
        settle(500)

        // No forced focus: the first Down lands on the top bar, the next one on the filters, the
        // third one on the first result, the way a remote user walks into the grid.
        compose.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Back").assertIsFocused()
        compose.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("All").assertIsFocused()
        compose.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Grid video 1").assertIsFocused()

        compose.onNodeWithText("Grid video 1").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("Grid video 2").assertIsFocused()

        compose.onNodeWithText("Grid video 2").performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Grid video 5").assertIsFocused()

        compose.onNodeWithText("Grid video 5").performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("Grid video 4").assertIsFocused()

        // The remote's OK button opens the focused result.
        compose.onNodeWithText("Grid video 4").performKeyInput { pressKey(Key.DirectionCenter) }
        assert(opened.contains("play:grid000004")) { "The remote's OK button did not open the focused result: $opened" }
    }

    /** Search results use the same multi-column grid as Home on tablets and TVs (#547). */
    @Test
    @Config(qualifiers = TV_LIGHT)
    fun tvSearchResultGrid() {
        val videos = (1..4).map {
            VideoItem("grid00000$it", "Grid video $it", channelName = "Channel $it", channelAvatar = "", thumbnail = "")
        }
        val channel = ChannelItem("https://www.youtube.com/@fullspan", "fullspan", "Full span channel", avatar = null)
        host { SearchResultGrid(videos + channel, emptyMap()) }
        settle(500)
        shot("tv_search_results")
        val titles = compose.onAllNodes(hasText("Grid video ", substring = true)).fetchSemanticsNodes()
        assert(titles.size >= 2) { "Search results did not render" }
        val first = titles[0].boundsInRoot
        val second = titles[1].boundsInRoot
        assert(kotlin.math.abs(first.top - second.top) < 1f) { "The first two results are not on the same row: $first vs $second" }
        assert(first.left < second.left) { "The second result is not to the right of the first: $first vs $second" }
        val row = compose.onAllNodes(hasText("Full span channel", substring = true)).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
        assert(row != null) { "The channel row did not render" }
        assert(row!!.width > first.width * 1.5f) { "The channel row does not span the grid: $row vs $first" }
    }

    /** The whole app: Home feed, tabs and navigation, and the watch page with a real video. */
    @Test fun appTour() {
        assumeLiveScreens()
        compose.setContent { StreamTubeRoot(c, hooks, emptyFlow(), emptyFlow(), emptyFlow()) }
        waitFor(120_000, "the home feed") { exists(" views") }
        settle(8000)
        shot("app_home")

        compose.onNode(hasText("Subscriptions") and !hasSetTextAction()).performClick()
        settle(1500)
        shot("app_subscriptions_empty")

        compose.onAllNodes(hasText("You")).onFirst().performClick()
        settle(1500)
        shot("app_you")

        compose.onAllNodes(hasText("Home")).onFirst().performClick()
        settle(1500)
        compose.onAllNodes(hasContentDescription("Search")).onFirst().performClick()
        settle(800)
        compose.onNode(hasSetTextAction()).performTextInput("never gonna give you up")
        settle(2500)
        shot("app_search_suggestions")
        compose.onNode(hasSetTextAction()).performImeAction()
        waitFor(waitingFor = "search results for Rick Astley") { exists("Rick Astley") }
        settle(5000)
        shot("app_search_results")

        compose.onAllNodes(hasText("Never Gonna Give You Up", substring = true, ignoreCase = true) and !hasSetTextAction()).onFirst().performClick()
        waitFor(waitingFor = "the watch page") { exists("Subscribe") || exists("Subscribed") }
        settle(8000)
        shot("app_watch")

        compose.onAllNodes(hasContentDescription("Dislike")).onFirst().performClick()
        settle(1500)
        assert(exists("Remove dislike") || compose.onAllNodes(hasContentDescription("Remove dislike")).fetchSemanticsNodes().isNotEmpty())
        compose.onAllNodes(hasText("Comments")).onFirst().performClick()
        waitFor(waitingFor = "the comments card") { exists("Newest") }
        settle(5000)
        shot("app_watch_comments")
    }
}

/** A light-theme pass over a couple of pages. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_LIGHT)
class LightScreensTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val c get() = ApplicationProvider.getApplicationContext<StreamTubeApp>().container
    private val hooks = object : ActivityHooks {
        override val isInPictureInPicture = false
        override fun setFullscreen(on: Boolean, portraitVideo: Boolean) {}
        override fun ensureMediaSession() {}
    }

    @org.junit.Before fun warmUp() = warmUpNativeGraphics()

    @Test fun homeLight() {
        assumeLiveScreens()
        compose.setContent { StreamTubeRoot(c, hooks, emptyFlow(), emptyFlow(), emptyFlow()) }
        compose.waitUntil(120_000) { compose.onAllNodes(hasText(" views", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val end = System.currentTimeMillis() + 8000
        while (System.currentTimeMillis() < end) { compose.mainClock.advanceTimeBy(100); Thread.sleep(100) }
        compose.onRoot().captureRoboImage("screenshots/app_home_light.png")
    }
}

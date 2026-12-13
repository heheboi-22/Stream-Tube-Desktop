package com.streamtube.app

import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.test.core.app.ApplicationProvider
import com.streamtube.app.data.SearchFilter
import com.streamtube.app.data.model.ChannelItem
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.data.net.Http
import com.streamtube.app.player.DashManifest
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

/**
 * Talks to the real YouTube, SponsorBlock, Return YouTube Dislike and DeArrow servers,
 * the same way the app does, and checks the results are usable for playback.
 */
@RunWith(RobolectricTestRunner::class)

class LiveYouTubeTest {
    private val c get() = (ApplicationProvider.getApplicationContext<StreamTubeApp>()).container

    // "Me at the zoo" never changes and always has streams; a long popular talk for chapters/comments.
    private val zoo = "jNQXAC9IVRw"
    private val popular = "dQw4w9WgXcQ"

    @Test fun search() = runBlocking {
        val r = c.youtube.search("linus tech tips", SearchFilter.All)
        assertTrue("search returned ${r.items.size}", r.items.size >= 10)
        assertTrue(r.items.any { it is VideoItem })
        assertTrue(r.items.any { it is ChannelItem })
        val more = c.youtube.searchMore("linus tech tips", SearchFilter.All, r.nextPage!!)
        assertTrue(more.items.isNotEmpty())
        val sugg = c.youtube.suggestions("minecraf")
        assertTrue("suggestions $sugg", sugg.isNotEmpty())
    }

    @Test fun videoStreamsBuildAPlayableManifest() = runBlocking {
        val d = c.youtube.video(popular)
        assertEquals(popular, d.id)
        assertTrue(d.title.isNotBlank())
        assertTrue("video streams", d.videoStreams.isNotEmpty())
        assertTrue("audio streams", d.audioStreams.isNotEmpty())
        val v = d.videoStreams.filter { it.hasIndex && it.codecFamily == "h264" }.maxBy { it.height }
        val a = d.audioStreams.first { it.hasIndex }
        val mpd = DashManifest.build(d.durationSec, listOf(v), listOf(a), d.captions)
        val parsed = DashManifestParser().parse(android.net.Uri.parse("https://localhost/"), ByteArrayInputStream(mpd.toByteArray()))
        val sets = parsed.getPeriod(0).adaptationSets
        assertTrue("adaptation sets ${sets.size}", sets.size >= 2)
        // The stream servers must answer a ranged request the way ExoPlayer will make it.
        for (url in listOf(v.url, a.url)) {
            val req = Request.Builder().url(url).header("Range", "bytes=0-${a.initEnd}").build()
            Http.mediaClient.newCall(req).execute().use { res ->
                assertTrue("HTTP ${res.code} for stream", res.code == 206 || res.code == 200)
                assertTrue((res.body?.bytes()?.size ?: 0) > 0)
            }
        }
        assertTrue("related", d.related.isNotEmpty())
        assertTrue("storyboards", d.storyboards.isNotEmpty())
    }

    @Test fun oldVideoAndComments() = runBlocking {
        val d = c.youtube.video(zoo)
        assertTrue(d.muxedStreams.isNotEmpty() || d.videoStreams.isNotEmpty())
        val comments = c.youtube.comments(zoo)
        assertTrue("comments ${comments.items.size}", comments.items.isNotEmpty())
        assertTrue(comments.items.first().text.isNotBlank())
    }

    @Test fun channelTabsAndFeed() = runBlocking {
        val ch = c.youtube.channel("https://www.youtube.com/channel/UCXuqSBlHAE6Xw-yeJA0Tunw")
        assertTrue(ch.name.isNotBlank())
        assertNotNull(ch.avatar)
        assertTrue("tabs ${ch.tabs.map { it.name }}", ch.tabs.any { it.name == "Videos" })
        val videos = c.youtube.channelTab(ch.tabs.first { it.name == "Videos" }.handler!!)
        assertTrue(videos.items.size >= 10)
        val feed = c.youtube.channelFeed(ch.url)
        assertTrue("rss ${feed.size}", feed.size >= 5)
        assertTrue(feed.all { (it.uploadedAt ?: 0) > 0 })
    }

    @Test fun playlist() = runBlocking {
        // YouTube's own "Popular music videos" style list: use a stable long-lived playlist.
        val p = c.youtube.playlist("https://www.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI")
        assertTrue(p.name.isNotBlank())
        assertTrue("items ${p.items.size}", p.items.isNotEmpty())
    }

    @Test fun linkResolution() = runBlocking {
        val v = c.youtube.resolveLink("https://youtu.be/$popular?t=42")
        assertTrue(v is com.streamtube.app.data.ResolvedLink.Video)
        assertEquals(42L, (v as com.streamtube.app.data.ResolvedLink.Video).startSec)
        assertTrue(c.youtube.resolveLink("https://www.youtube.com/@MKBHD") is com.streamtube.app.data.ResolvedLink.Channel)
        assertTrue(c.youtube.resolveLink("https://www.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI") is com.streamtube.app.data.ResolvedLink.Playlist)
    }

    @Test fun communityServices() = runBlocking {
        val votes = c.dislikes.votes(popular)
        assertTrue("likes ${votes.likes}", votes.likes > 1_000_000)
        assertTrue("dislikes ${votes.dislikes}", votes.dislikes > 0)
        // Requests must work even if a video has no segments.
        c.sponsorBlock.segments(c.settings.current.sbServer, popular)
        val withSegments = c.sponsorBlock.segments(c.settings.current.sbServer, "kJQP7kiw5Fk")
        println("SponsorBlock segments: ${withSegments.size}")
        c.deArrow.branding(c.settings.current.daServer, c.settings.current.daThumbServer, popular)
        val info = c.sponsorBlock.userInfo(c.settings.current.sbServer, "streamtube-test-" + "x".repeat(30))
        assertEquals(0, info.segmentCount)
    }
}

package com.streamtube.app

import com.streamtube.app.data.ContentFilter
import com.streamtube.app.data.backup.SubscriptionFormats
import com.streamtube.app.data.db.Subscription
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.data.prefs.AppSettings
import com.streamtube.app.data.prefs.SbCategory
import com.streamtube.app.data.prefs.SegmentAction
import com.streamtube.app.data.prefs.decodeSbActions
import com.streamtube.app.data.prefs.encodeSbActions
import com.streamtube.app.download.DownloadRepository
import com.streamtube.app.player.PlayerState
import androidx.media3.common.text.Cue
import com.streamtube.app.ui.screens.watch.alignCaptionCue
import com.streamtube.app.ui.screens.watch.normalizeCaptionAlign
import com.streamtube.app.ui.components.parseTimestamp
import com.streamtube.app.ui.screens.library.dayLabel
import com.streamtube.app.ui.youTubeReason
import com.streamtube.app.util.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.time.ZoneId

/** Pure logic: formats, filters, settings encoding and subscription file formats. */
@RunWith(RobolectricTestRunner::class)
class LogicTest {
    private val id1 = "UCXuqSBlHAE6Xw-yeJA0Tunw"
    private val id2 = "UC-lHJZR3Gqxm24_Vd_AJ5Yw"

    @Test fun formatting() {
        assertEquals("3:05", Format.duration(185))
        assertEquals("1:01:01", Format.duration(3661))
        assertEquals("0:00", Format.position(0))
        assertEquals("a • b", Format.meta("a", null, "", "b"))
    }

    @Test fun playbackErrorsShowOnlyYouTubesReason() {
        assertEquals("This video is not available", youTubeReason("Got error UNPLAYABLE: \"This video is not available\""))
        assertEquals("Video unavailable", youTubeReason("Video unavailable"))
    }

    @Test fun timestamps() {
        assertEquals(65L, parseTimestamp("1:05"))
        assertEquals(3723L, parseTimestamp("1:02:03"))
    }

    @Test fun sponsorBlockActionsRoundTrip() {
        val m = SbCategory.entries.associate { it.key to SegmentAction.Ask }.toMutableMap()
        m["sponsor"] = SegmentAction.Off
        val back = decodeSbActions(encodeSbActions(m))
        assertEquals(SegmentAction.Off, back["sponsor"])
        assertEquals(SegmentAction.Ask, back["intro"])
        // Missing or broken entries fall back to the defaults.
        assertEquals(SbCategory.Sponsor.default, decodeSbActions("garbage")["sponsor"])
    }

    @Test fun movingAQueuedVideoKeepsTheCurrentOne() {
        fun v(id: String) = VideoItem(id, id)
        val s = PlayerState(current = v("c"), queue = listOf("a", "b", "c", "d").map(::v), queueIndex = 2)
        val next = s.withQueued(v("a"), next = true)
        assertEquals(listOf("b", "c", "a", "d"), next.queue.map { it.id })
        assertEquals("c", next.queue[next.queueIndex].id)
        val last = s.withQueued(v("d"), next = false)
        assertEquals(listOf("a", "b", "c", "d"), last.queue.map { it.id })
        assertEquals(2, last.queueIndex)
        assertEquals("e", s.withQueued(v("e"), next = false).queue.last().id)
    }

    @Test fun recommendedVideoKeepsTheCurrentOneForPrevious() {
        fun v(id: String) = VideoItem(id, id)
        val a = PlayerState(current = v("a"), queue = listOf(v("a")), queueIndex = 0)
        val b = a.withRecommended(v("b"))
        assertEquals(listOf("a", "b"), b.queue.map { it.id })
        assertEquals(1, b.queueIndex)
        assertTrue(b.hasPrevious)
        // a second pick keeps the whole way back, and nothing is queued after it: autoplay decides what follows
        val c = b.copy(current = v("b")).withRecommended(v("c"))
        assertEquals(listOf("a", "b", "c"), c.queue.map { it.id })
        assertEquals(c.queue.lastIndex, c.queueIndex)
        // picking an earlier video again moves it instead of repeating it
        assertEquals(listOf("b", "c", "a"), c.copy(current = v("c")).withRecommended(v("a")).queue.map { it.id })
        assertEquals(listOf("a", "b"), PlayerState(current = v("a")).withRecommended(v("b")).queue.map { it.id })
    }

    @Test fun theIconFollowsThePickedAccent() {
        assertEquals(AppIcon.Pink, AppIcon.of(null))
        AppIcon.entries.forEach { assertEquals(it, AppIcon.of(it.accent)) }
        assertEquals(AppIcon.Blue, AppIcon.of(0xFF3090F0))
    }

    @Test fun captionAlignmentMovesTextCuesToTheChosenSide() {
        val cue = Cue.Builder().setText("Hello").setPosition(0f).setPositionAnchor(Cue.ANCHOR_TYPE_START).setSize(1f).build()
        val left = alignCaptionCue(cue, "left")
        assertEquals(android.text.Layout.Alignment.ALIGN_NORMAL, left.textAlignment)
        assertEquals(Cue.ANCHOR_TYPE_START, left.positionAnchor)
        assertEquals(0.05f, left.position, 0.0001f)
        assertEquals(Cue.DIMEN_UNSET, left.size, 0.0001f)
        val center = alignCaptionCue(cue, "center")
        assertEquals(android.text.Layout.Alignment.ALIGN_CENTER, center.textAlignment)
        assertEquals(Cue.ANCHOR_TYPE_MIDDLE, center.positionAnchor)
        assertEquals(0.5f, center.position, 0.0001f)
        val right = alignCaptionCue(cue, "right")
        assertEquals(android.text.Layout.Alignment.ALIGN_OPPOSITE, right.textAlignment)
        assertEquals(Cue.ANCHOR_TYPE_END, right.positionAnchor)
        assertEquals(0.95f, right.position, 0.0001f)
        assertEquals("center", normalizeCaptionAlign("top"))
        assertEquals("right", normalizeCaptionAlign("right"))
    }

    @Test fun downloadNamesFitTheFileSystem() {
        assertEquals("a_b", DownloadRepository.sanitize("a/b"))
        assertEquals("video", DownloadRepository.sanitize("  "))
        for (title in listOf("\u0928".repeat(150), "\uD83D\uDE00".repeat(100), "x" + "\uD83D\uDE00".repeat(100))) {
            val name = DownloadRepository.sanitize(title)
            assertTrue((name + " [dQw4w9WgXcQ].mp4").toByteArray().size <= 255)
            // No emoji is cut in half.
            assertEquals(name, String(name.toByteArray()))
        }
    }

    @Test fun contentFilter() {
        val s = AppSettings(hideShorts = true, hideWatched = true, blockedKeywords = setOf("Reaction"))
        val f = ContentFilter(s, setOf("https://www.youtube.com/channel/blocked"), setOf("watched"))
        val ok = VideoItem("a", "Normal video", channelUrl = "x")
        assertTrue(f.allowsVideo(ok))
        assertFalse(f.allowsVideo(ok.copy(isShort = true)))
        assertTrue(f.allowsVideo(ok.copy(isShort = true), allowShorts = true))
        assertFalse(f.allowsVideo(ok.copy(id = "watched")))
        assertFalse(f.allowsVideo(ok.copy(title = "My reaction to this")))
        assertFalse(f.allowsVideo(ok.copy(channelUrl = "https://www.youtube.com/channel/blocked")))
    }

    @Test fun notInterestedVideosStayOutOfFeeds() {
        val f = ContentFilter(AppSettings(notInterested = setOf("gone")), emptySet(), emptySet())
        assertFalse(f.allowsVideo(VideoItem("gone", "Marked")))
        assertTrue(f.allowsVideo(VideoItem("kept", "Not marked")))
    }

    @Test fun historyDayLabels() {
        val today = LocalDate.of(2026, 3, 18)
        fun ms(d: LocalDate) = d.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals("Today", dayLabel(ms(today), today))
        assertEquals("Yesterday", dayLabel(ms(today.minusDays(1)), today))
        assertEquals("Monday", dayLabel(ms(LocalDate.of(2026, 3, 16)), today))
        assertEquals("Jan 2", dayLabel(ms(LocalDate.of(2026, 1, 2)), today))
        assertEquals("Dec 31, 2025", dayLabel(ms(LocalDate.of(2025, 12, 31)), today))
    }

    private val subs = listOf(
        Subscription(SubscriptionFormats.channelUrl(id1), id1, "Marques Brownlee", null),
        Subscription(SubscriptionFormats.channelUrl(id2), id2, "Tom, \"Scott\" & Co", null),
    )

    @Test fun newPipeRoundTrip() {
        val text = SubscriptionFormats.toNewPipe(subs)
        assertEquals(SubscriptionFormats.Format.NewPipe, SubscriptionFormats.detect(text))
        assertEquals(subs.map { it.channelId to it.name }, SubscriptionFormats.parse(text, SubscriptionFormats.Format.NewPipe).map { it.channelId to it.name })
    }

    @Test fun opmlRoundTrip() {
        val text = SubscriptionFormats.toOpml(subs)
        assertEquals(SubscriptionFormats.Format.Opml, SubscriptionFormats.detect(text))
        assertEquals(subs.map { it.channelId to it.name }, SubscriptionFormats.parse(text, SubscriptionFormats.Format.Opml).map { it.channelId to it.name })
    }

    @Test fun takeoutRoundTrip() {
        val text = SubscriptionFormats.toTakeoutCsv(subs)
        assertEquals(SubscriptionFormats.Format.Takeout, SubscriptionFormats.detect(text))
        assertEquals(subs.map { it.channelId to it.name }, SubscriptionFormats.parse(text, SubscriptionFormats.Format.Takeout).map { it.channelId to it.name })
    }

    @Test fun realTakeoutFile() {
        // Exactly what Google Takeout writes, including the BOM and Windows line endings.
        val text = "﻿Channel Id,Channel Url,Channel Title\r\n$id1,http://www.youtube.com/channel/$id1,Marques Brownlee\r\n\r\n"
        val parsed = SubscriptionFormats.parse(text, SubscriptionFormats.detect(text)!!)
        assertEquals(listOf(id1 to "Marques Brownlee"), parsed.map { it.channelId to it.name.trim() })
    }

    @Test fun freeTubeProfiles() {
        val text = """{"name":"All Channels","bgColor":"#000","textColor":"#fff","subscriptions":[{"id":"$id1","name":"MKBHD","thumbnail":"https://yt3.ggpht.com/a.jpg"},{"id":"$id2","name":"Tom"}],"_id":"allChannels"}
{"name":"Tech","subscriptions":[{"id":"$id1","name":"MKBHD"}],"_id":"x1"}
"""
        assertEquals(SubscriptionFormats.Format.FreeTube, SubscriptionFormats.detect(text))
        val parsed = SubscriptionFormats.parse(text, SubscriptionFormats.Format.FreeTube)
        assertEquals(listOf(id1, id2), parsed.map { it.channelId })
        assertEquals("https://yt3.ggpht.com/a.jpg", parsed.first().avatar)
    }

    @Test fun newPipeIgnoresOtherServices() {
        val text = """{"app_version":"0.27.0","app_version_int":1001,"subscriptions":[
            {"service_id":0,"url":"https://www.youtube.com/channel/$id1","name":"A"},
            {"service_id":1,"url":"https://soundcloud.com/someone","name":"B"}]}"""
        assertEquals(listOf(id1), SubscriptionFormats.parse(text, SubscriptionFormats.detect(text)!!).map { it.channelId })
    }

    @Test fun filmstripMovesTimeWithTheFinger() {
        val board = com.streamtube.app.data.model.StoryboardSet(listOf("u"), 160, 90, 60, 2_000, 5, 5)
        val scale = com.streamtube.app.ui.screens.watch.FilmScale(board, 120_000)
        assertEquals(12_000L, scale.moved(10_000, -100f, 100f, 120_000))
        assertEquals(9_000L, scale.moved(10_000, 50f, 100f, 120_000))
        assertEquals(0L, scale.moved(1_000, 500f, 100f, 120_000))
        assertEquals(120_000L, scale.moved(119_000, -500f, 100f, 120_000))
        assertEquals(1_000L, com.streamtube.app.ui.screens.watch.FilmScale(null, 20_000).frameMs)
    }
}

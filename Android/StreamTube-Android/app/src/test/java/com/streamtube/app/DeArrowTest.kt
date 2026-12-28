package com.streamtube.app

import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.data.services.DeArrow
import com.streamtube.app.ui.components.thumbnailCandidates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeArrowTest {
    private val thumbServer = "https://dearrow-thumb.ajay.app"

    @Test fun ranksLockedThenMostVotedForTitlesAndThumbnails() {
        val json = """
            {
              "abc12345678": {
                "titles": [
                  { "title": "Popular vote", "original": false, "votes": 9, "locked": false },
                  { "title": ">Locked >Title", "original": false, "votes": 1, "locked": true },
                  { "title": "Ignored negative", "original": false, "votes": -2, "locked": false }
                ],
                "thumbnails": [
                  { "timestamp": 12.0, "original": false, "votes": 5, "locked": false },
                  { "timestamp": 45.12, "original": false, "votes": 1, "locked": true },
                  { "timestamp": 3.0, "original": false, "votes": 9, "locked": false }
                ]
              }
            }
        """.trimIndent()
        val b = DeArrow.parseBranding(json, "abc12345678", thumbServer)
        assertEquals("Locked Title", b.title)
        assertEquals("$thumbServer/api/v1/getThumbnail?videoID=abc12345678&time=45.12", b.thumbnail)
        assertFalse(b.keepOriginalThumbnail)

        val byVotes = """
            {
              "abc12345678": {
                "titles": [
                  { "title": "Lower", "original": false, "votes": 2 },
                  { "title": "Higher", "original": false, "votes": 7 }
                ],
                "thumbnails": [
                  { "timestamp": 12.0, "original": false, "votes": 2 },
                  { "timestamp": 8.5, "original": false, "votes": 9 }
                ]
              }
            }
        """.trimIndent()
        val b2 = DeArrow.parseBranding(byVotes, "abc12345678", thumbServer)
        assertEquals("Higher", b2.title)
        assertEquals("$thumbServer/api/v1/getThumbnail?videoID=abc12345678&time=8.5", b2.thumbnail)
    }

    @Test fun winningOriginalKeepsYouTubeTitleAndThumbnail() {
        val json = """
            {
              "jNQXAC9IVRw": {
                "titles": [
                  { "title": "Me at the zoo", "original": true, "votes": 10, "locked": true },
                  { "title": "Talking about elephants", "original": false, "votes": 4 }
                ],
                "thumbnails": [
                  { "original": true, "votes": 4, "locked": true },
                  { "timestamp": 30.0, "original": false, "votes": 1 }
                ]
              }
            }
        """.trimIndent()
        val b = DeArrow.parseBranding(json, "jNQXAC9IVRw", thumbServer)
        assertNull(b.title)
        assertNull(b.thumbnail)
        assertTrue(b.keepOriginalThumbnail)
    }

    @Test fun skipsInvalidAndSubSecondTimestampsAndFallsBackToAutoFrame() {
        val withValidFallback = """
            {
              "vid1": {
                "thumbnails": [
                  { "timestamp": null, "votes": 5 },
                  { "timestamp": 0.0, "votes": 4 },
                  { "timestamp": 0.5, "votes": 3 },
                  { "timestamp": 20.5, "votes": 1 }
                ]
              }
            }
        """.trimIndent()
        assertEquals(
            "$thumbServer/api/v1/getThumbnail?videoID=vid1&time=20.5",
            DeArrow.parseBranding(withValidFallback, "vid1", thumbServer).thumbnail,
        )

        val onlyEarly = """{ "vid2": { "thumbnails": [{ "timestamp": 0.0, "votes": 3 }] } }"""
        assertEquals(
            "$thumbServer/api/v1/getThumbnail?videoID=vid2",
            DeArrow.parseBranding(onlyEarly, "vid2", "$thumbServer/").thumbnail,
        )

        val emptyThumbs = """{ "vid3": { "thumbnails": [], "randomTime": 0.25 } }"""
        assertEquals(
            "$thumbServer/api/v1/getThumbnail?videoID=vid3",
            DeArrow.parseBranding(emptyThumbs, "vid3", thumbServer).thumbnail,
        )
    }

    @Test fun missingVideoOr404UsesAutoFrameUrl() {
        val missing = DeArrow.parseBranding("{}", "M7lc1UVf-VE", thumbServer)
        assertNull(missing.title)
        assertEquals("$thumbServer/api/v1/getThumbnail?videoID=M7lc1UVf-VE", missing.thumbnail)
        assertFalse(missing.keepOriginalThumbnail)

        val notFound = DeArrow.parseBranding(null, "M7lc1UVf-VE", thumbServer)
        assertNull(notFound.title)
        assertEquals("$thumbServer/api/v1/getThumbnail?videoID=M7lc1UVf-VE", notFound.thumbnail)
        assertFalse(notFound.keepOriginalThumbnail)
    }

    @Test fun cleanTitleStripsAllFormattingMarkers() {
        assertEquals("iPhone 16 Pro review", DeArrow.cleanTitle(">iPhone 16 >Pro review"))
    }

    @Test fun thumbnailCandidatesAddsHq2OnlyForRegularVideosWithOverride() {
        val regular = VideoItem(id = "abc12345678", title = "T", channelName = "C", thumbnail = "https://i.ytimg.com/vi/abc12345678/hqdefault.jpg")
        val deArrow = "$thumbServer/api/v1/getThumbnail?videoID=abc12345678"
        assertEquals(
            listOf(deArrow, "https://i.ytimg.com/vi/abc12345678/hq2.jpg", regular.thumbnail),
            thumbnailCandidates(regular, deArrow),
        )
        assertEquals(listOf(regular.thumbnail), thumbnailCandidates(regular, null))

        val live = regular.copy(isLive = true)
        assertEquals(listOf(deArrow, live.thumbnail), thumbnailCandidates(live, deArrow))

        val upcoming = regular.copy(isUpcoming = true)
        assertEquals(listOf(deArrow, upcoming.thumbnail), thumbnailCandidates(upcoming, deArrow))

        val short = regular.copy(isShort = true)
        assertEquals(listOf(deArrow, short.thumbnail), thumbnailCandidates(short, deArrow))
    }
}

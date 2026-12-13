package com.streamtube.app

import com.streamtube.app.data.account.AccountRepository
import com.streamtube.app.data.account.MemorySecureStore
import com.streamtube.app.data.innertube.InnerTube
import com.streamtube.app.data.innertube.SearchFilters
import com.streamtube.app.data.innertube.YouTubeWeb
import com.streamtube.app.data.model.ChannelItem
import com.streamtube.app.data.model.VideoItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The requests ported from the desktop app, against live YouTube. */
@RunWith(RobolectricTestRunner::class)
class LiveInnerTubeTest {

    @Test fun searchFilterEncoding() {
        // Matches the desktop app's encoder: date=this week, type=video.
        assertEquals("EgQIAxAB", SearchFilters(date = 3, type = 1).encode())
        assertEquals("CAI%3D".replace("%3D", "="), SearchFilters(sort = 2).encode())
        assertNull(SearchFilters().encode())
        assertEquals("EgJAAQ==", SearchFilters(live = true).encode())
    }

    @Test fun filteredSearch() = runBlocking {
        val all = YouTubeWeb.search("lofi hip hop", SearchFilters())
        assertTrue("results", all.items.size >= 10)
        assertNotNull("continuation", all.continuation)
        val channels = YouTubeWeb.search("marques brownlee", SearchFilters(type = 2))
        assertTrue("only channels: ${channels.items.map { it::class.simpleName }}", channels.items.isNotEmpty() && channels.items.all { it is ChannelItem })
        val recent = YouTubeWeb.search("news", SearchFilters(date = 2, type = 1))
        val videos = recent.items.filterIsInstance<VideoItem>()
        assertTrue("videos from today", videos.size >= 5)
        assertTrue("uploaded today: ${videos.map { it.uploadedText }}", videos.count { it.uploadedText?.let { t -> "hour" in t || "minute" in t || "second" in t } == true } >= videos.size * 3 / 4)
        val more = YouTubeWeb.searchMore(all.continuation!!)
        assertTrue("next page", more.items.isNotEmpty())
    }

    @Test fun shortsFeed() = runBlocking {
        val (first, token) = YouTubeWeb.shortsFeed(null, null)
        assertTrue("shorts: $first", first.size >= 3)
        assertTrue(first.all { it.isShort && it.id.length == 11 })
        assertNotNull(token)
        val (next, _) = YouTubeWeb.shortsFeed(token, null)
        assertTrue("more shorts", next.isNotEmpty())
        val (seeded, _) = YouTubeWeb.shortsFeed(null, first.first().id)
        assertTrue("seeded shorts", seeded.isNotEmpty())
    }

    @Test fun channelHome() = runBlocking {
        val home = YouTubeWeb.channelHome("UCBJycsmduvYEL83R_U4JriQ")
        assertTrue("shelves: ${home.shelves.map { it.title }}", home.shelves.size >= 2)
        assertTrue(home.shelves.all { it.title.isNotBlank() && it.items.isNotEmpty() })
    }

    @Test fun commentsSortAndImages() = runBlocking {
        val entry = YouTubeWeb.commentsEntry("q6fgVVmdpgY")
        assertNotNull(entry.token)
        val top = YouTubeWeb.comments(entry.token!!)
        assertTrue("comments", top.comments.size >= 10)
        assertNotNull("sort top", top.sortTopToken)
        assertNotNull("sort newest", top.sortNewToken)
        assertTrue(top.comments.all { it.id.isNotEmpty() && it.author.isNotEmpty() })
        assertTrue("signed out: no own-comment commands", top.comments.all { it.edit == null && it.deleteActions.isEmpty() })
        val newest = YouTubeWeb.comments(top.sortNewToken!!)
        assertTrue("newest", newest.comments.isNotEmpty())
        assertTrue("different order", newest.comments.map { it.id } != top.comments.map { it.id })
        val withReplies = top.comments.first { it.repliesToken != null }
        val replies = YouTubeWeb.comments(withReplies.repliesToken!!)
        assertTrue("replies", replies.comments.isNotEmpty())
        println("images on first page: " + top.comments.count { it.image != null })
        val more = YouTubeWeb.comments(top.continuation!!)
        assertTrue(more.comments.isNotEmpty())
    }

    @Test fun tvSignInCode() = runBlocking {
        val repo = AccountRepository(MemorySecureStore())
        val code = repo.startTvSignIn()
        assertTrue("user code ${code.userCode}", Regex("[A-Z0-9]{3,4}(-[A-Z0-9]{3,4}){2}").matches(code.userCode))
        assertTrue(code.activateUrl.startsWith("https://www.youtube.com/activate?user_code="))
        // Nobody approves it here: YouTube keeps answering "pending".
        assertEquals(com.streamtube.app.data.account.PollResult.Pending, repo.pollTvSignIn(code))
        assertNull(repo.tv.value)
        assertNull(repo.tvAuth())
    }

    @Test fun sapisidHashFormat() {
        val h = InnerTube.sapisidHash(mapOf("SAPISID" to "abc", "__Secure-3PAPISID" to "def"), nowSec = 1700000000)!!
        // SHA-1 of "1700000000 abc https://www.youtube.com"
        val expected = java.security.MessageDigest.getInstance("SHA-1").digest("1700000000 abc https://www.youtube.com".toByteArray()).joinToString("") { "%02x".format(it) }
        assertTrue(h.startsWith("SAPISIDHASH 1700000000_$expected"))
        assertTrue(h.contains("SAPISID3PHASH 1700000000_"))
        assertNull(InnerTube.sapisidHash(emptyMap()))
    }
}

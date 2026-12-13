package com.streamtube.app

import com.streamtube.app.data.innertube.EndScreen
import com.streamtube.app.data.innertube.EndScreenTarget
import com.streamtube.app.data.innertube.InnerTube
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** End screen cards: found in a watch page and read into positions and targets. */
class EndScreenTest {
    @Test fun extractsThePlayerResponseFromAWatchPage() {
        val html = """<script>var ytInitialPlayerResponse = {"a":"x}\"{","b":{"c":1}};var meta = 1;</script>"""
        assertEquals("""{"a":"x}\"{","b":{"c":1}}""", EndScreen.extractObject(html, "ytInitialPlayerResponse"))
        assertNull(EndScreen.extractObject("<html></html>", "ytInitialPlayerResponse"))
    }

    @Test fun parsesVideoPlaylistAndChannelCards() {
        val r = InnerTube.parse(
            """{"endscreen":{"endscreenRenderer":{"elements":[
              {"endscreenElementRenderer":{"style":"VIDEO","left":0.27,"top":0.19,"width":0.45,"aspectRatio":1.7777778,"startMs":"1536206","endMs":"1541206",
                "title":{"simpleText":"Next one"},"image":{"thumbnails":[{"url":"//i.ytimg.com/a.jpg"}]},"endpoint":{"watchEndpoint":{"videoId":"abc"}}}},
              {"endscreenElementRenderer":{"style":"CHANNEL","left":0.1,"top":0.1,"width":0.2,"aspectRatio":1,"startMs":"1","endMs":"9","endpoint":{"browseEndpoint":{"browseId":"UCx"}}}},
              {"endscreenElementRenderer":{"style":"PLAYLIST","left":0,"top":0,"width":0.3,"startMs":"1","endMs":"9","endpoint":{"watchEndpoint":{"videoId":"v1","playlistId":"PL1"}}}},
              {"endscreenElementRenderer":{"style":"WEBSITE","left":0,"top":0,"width":0.3,"startMs":"1","endMs":"9","endpoint":{"urlEndpoint":{"url":"x"}}}},
              {"endscreenElementRenderer":{"style":"VIDEO","left":0,"top":0,"width":0,"startMs":"1","endMs":"9","endpoint":{"watchEndpoint":{"videoId":"zero"}}}}
            ]}}}"""
        )
        val cards = EndScreen.parse(r)
        assertEquals(3, cards.size)
        assertEquals(EndScreenTarget.Video("abc"), cards[0].target)
        assertEquals("https://i.ytimg.com/a.jpg", cards[0].image)
        assertEquals(1536206L, cards[0].startMs)
        assertEquals(0.45f, cards[0].width, 0.001f)
        assertEquals(EndScreenTarget.Channel("UCx"), cards[1].target)
        assertEquals(EndScreenTarget.Playlist("PL1", "v1"), cards[2].target)
    }
}

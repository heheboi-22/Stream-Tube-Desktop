package com.streamtube.app.data.innertube

import com.streamtube.app.data.innertube.J.get
import com.streamtube.app.data.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import okhttp3.Request

/** Where an end screen card leads. */
sealed interface EndScreenTarget {
    data class Video(val id: String) : EndScreenTarget
    data class Playlist(val id: String, val videoId: String?) : EndScreenTarget
    data class Channel(val id: String) : EndScreenTarget
}

/** One card the creator placed over the last seconds of the video; position and size are fractions of the picture. */
data class EndScreenElement(
    val style: String,
    val title: String,
    val image: String?,
    val left: Float,
    val top: Float,
    val width: Float,
    val aspectRatio: Float,
    val startMs: Long,
    val endMs: Long,
    val target: EndScreenTarget,
)

/** A video's end screen cards (port of the desktop app's parse_endscreen). */
object EndScreen {
    /**
     * Read from the watch page, which carries the player response with its end screen;
     * the player API itself refuses requests without a proof-of-origin token.
     */
    suspend fun fetch(videoId: String): List<EndScreenElement> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://www.youtube.com/watch?v=$videoId&hl=${InnerTube.language}&gl=${InnerTube.region}&has_verified=1&bpctr=9999999999")
            .header("User-Agent", Http.BROWSER_UA)
            .header("Accept-Language", InnerTube.language)
            .header("Cookie", "CONSENT=YES+1; SOCS=CAI")
            .build()
        val html = Http.client.newCall(req).execute().use { if (it.isSuccessful) it.body.string() else "" }
        val json = extractObject(html, "ytInitialPlayerResponse") ?: return@withContext emptyList()
        parse(InnerTube.parse(json))
    }

    /** The JSON object assigned to [name] in a page's script, found by matching braces outside strings. */
    internal fun extractObject(html: String, name: String): String? {
        var i = html.indexOf("$name = {").takeIf { it >= 0 }?.let { it + name.length + 3 }
            ?: html.indexOf("$name={").takeIf { it >= 0 }?.let { it + name.length + 1 }
            ?: return null
        val start = i
        var depth = 0
        var inString = false
        while (i < html.length) {
            val ch = html[i]
            if (inString) {
                if (ch == '\\') i++ else if (ch == '"') inString = false
            } else when (ch) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> if (--depth == 0) return html.substring(start, i + 1)
            }
            i++
        }
        return null
    }

    private fun num(v: JsonElement?): Float? = (v as? kotlinx.serialization.json.JsonPrimitive)?.content?.toFloatOrNull()

    internal fun parse(r: JsonElement): List<EndScreenElement> {
        val out = ArrayList<EndScreenElement>()
        for (item in J.arr(J.at(r, "/endscreen/endscreenRenderer/elements"))) {
            val el = item["endscreenElementRenderer"] ?: continue
            val style = J.str(el["style"]).orEmpty()
            val width = num(el["width"]) ?: 0f
            val startMs = J.long(el["startMs"]) ?: 0L
            val endMs = J.long(el["endMs"]) ?: 0L
            if (width <= 0f || endMs <= startMs) continue
            val vid = J.s(el, "/endpoint/watchEndpoint/videoId")
            val target: EndScreenTarget = when {
                vid != null && style == "PLAYLIST" -> J.s(el, "/endpoint/watchEndpoint/playlistId")?.let { EndScreenTarget.Playlist(it, vid) } ?: EndScreenTarget.Video(vid)
                vid != null -> EndScreenTarget.Video(vid)
                else -> J.s(el, "/endpoint/watchPlaylistEndpoint/playlistId")?.let { EndScreenTarget.Playlist(it, null) }
                    ?: J.s(el, "/endpoint/browseEndpoint/browseId")?.let { id ->
                        if (id.startsWith("VL")) EndScreenTarget.Playlist(id.removePrefix("VL"), null) else EndScreenTarget.Channel(id)
                    }
                    ?: continue
            }
            val thumbs = J.arr(J.at(el, "/image/thumbnails"))
            out += EndScreenElement(
                style = style,
                title = J.optText(el["title"]).orEmpty(),
                image = thumbs.lastOrNull()?.let { J.str(it["url"]) }?.let { if (it.startsWith("//")) "https:$it" else it },
                left = num(el["left"]) ?: 0f,
                top = num(el["top"]) ?: 0f,
                width = width,
                aspectRatio = (num(el["aspectRatio"]) ?: (16f / 9f)).coerceAtLeast(0.25f),
                startMs = startMs, endMs = endMs, target = target,
            )
        }
        return out
    }
}

package com.streamtube.app.data.services

import com.streamtube.app.data.net.Http
import com.streamtube.app.data.prefs.SbCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

internal val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

internal fun sha256(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

private suspend fun getText(url: String): String? = withContext(Dispatchers.IO) {
    val req = Request.Builder().url(url).header("User-Agent", "StreamTube-Android").build()
    Http.client.newCall(req).execute().use { r ->
        when {
            r.code == 404 -> null
            !r.isSuccessful -> throw java.io.IOException("HTTP ${r.code}")
            else -> r.body.string()
        }
    }
}

// ------------------------------------------------------------------ SponsorBlock

data class Segment(
    val uuid: String,
    val category: SbCategory,
    val startMs: Long,
    val endMs: Long,
    val actionType: String,
) {
    val isHighlight: Boolean get() = category == SbCategory.Highlight || actionType == "poi"
    val durationMs: Long get() = endMs - startMs
}

@Serializable private data class SbVideo(val videoID: String, val segments: List<SbSegment> = emptyList())
@Serializable private data class SbSegment(val category: String, val actionType: String = "skip", val segment: List<Double>, val UUID: String)

@Serializable
data class SbUserInfo(
    val userID: String = "",
    val userName: String = "",
    val minutesSaved: Double = 0.0,
    val segmentCount: Int = 0,
    val viewCount: Long = 0,
    val ignoredSegmentCount: Int = 0,
    val reputation: Double = 0.0,
)

class SponsorBlock {
    private val cache = ConcurrentHashMap<String, List<Segment>>()

    /** Segments for [videoId]. Uses the hash-prefix API so the server never sees the video ID. */
    suspend fun segments(server: String, videoId: String): List<Segment> {
        cache[videoId]?.let { return it }
        val prefix = sha256(videoId).take(4)
        val categories = SbCategory.entries.joinToString(",", "[", "]") { "\"${it.key}\"" }
        val url = "${server.trimEnd('/')}/api/skipSegments/$prefix".toHttpUrl().newBuilder()
            .addQueryParameter("categories", categories)
            .addQueryParameter("actionTypes", "[\"skip\",\"poi\",\"mute\"]")
            .build().toString()
        val body = getText(url) ?: return emptyList<Segment>().also { cache[videoId] = it }
        val all = json.decodeFromString<List<SbVideo>>(body)
        val list = all.firstOrNull { it.videoID == videoId }?.segments.orEmpty().mapNotNull { s ->
            val cat = SbCategory.of(s.category) ?: return@mapNotNull null
            val start = (s.segment.getOrNull(0) ?: return@mapNotNull null) * 1000
            val end = (s.segment.getOrNull(1) ?: start / 1000) * 1000
            Segment(s.UUID, cat, start.toLong(), end.toLong(), s.actionType)
        }.sortedBy { it.startMs }
        cache[videoId] = list
        return list
    }

    /** Tells the server a segment was skipped, which counts toward the submitter's stats. */
    suspend fun reportSkip(server: String, uuid: String) = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${server.trimEnd('/')}/api/viewedVideoSponsorTime".toHttpUrl().newBuilder()
                .addQueryParameter("UUID", uuid).build()
            Http.client.newCall(Request.Builder().url(url).post(ByteArray(0).toRequestBody()).build()).execute().close()
        }
    }

    suspend fun userInfo(server: String, privateUserId: String): SbUserInfo {
        val url = "${server.trimEnd('/')}/api/userInfo".toHttpUrl().newBuilder()
            .addQueryParameter("userID", privateUserId).build().toString()
        val body = getText(url) ?: return SbUserInfo()
        return json.decodeFromString(body)
    }

    companion object {
        fun newUserId(): String {
            val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
            val rnd = java.security.SecureRandom()
            return (1..36).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
        }
    }
}

// ------------------------------------------------------- Return YouTube Dislike

@Serializable
data class Votes(val id: String = "", val likes: Long = -1, val dislikes: Long = -1, val rating: Double = 0.0, val viewCount: Long = -1, val deleted: Boolean = false)

class ReturnYouTubeDislike {
    private val cache = ConcurrentHashMap<String, Votes>()

    suspend fun votes(videoId: String): Votes {
        cache[videoId]?.let { return it }
        val body = getText("https://returnyoutubedislikeapi.com/votes?videoId=$videoId") ?: return Votes()
        return json.decodeFromString<Votes>(body).also { cache[videoId] = it }
    }
}

// --------------------------------------------------------------------- DeArrow

data class Branding(
    val title: String?,
    val thumbnail: String?,
    val keepOriginalThumbnail: Boolean = false,
)

@Serializable private data class DaTitle(val title: String, val original: Boolean = false, val votes: Int = 0, val locked: Boolean = false)
@Serializable private data class DaThumb(val timestamp: Double? = null, val original: Boolean = false, val votes: Int = 0, val locked: Boolean = false)
@Serializable private data class DaBranding(
    val titles: List<DaTitle> = emptyList(),
    val thumbnails: List<DaThumb> = emptyList(),
    val randomTime: Double? = null,
    val videoDuration: Double? = null,
)

class DeArrow {
    private val cache = ConcurrentHashMap<String, Branding>()

    private fun cacheKey(server: String, thumbServer: String, videoId: String): String =
        "${server.trimEnd('/')}|${thumbServer.trimEnd('/')}|$videoId"

    fun cached(videoId: String): Branding? = cache.entries.firstOrNull { it.key.endsWith("|$videoId") }?.value

    fun cached(server: String, thumbServer: String, videoId: String): Branding? =
        cache[cacheKey(server, thumbServer, videoId)]

    suspend fun branding(server: String, thumbServer: String, videoId: String): Branding {
        val key = cacheKey(server, thumbServer, videoId)
        cache[key]?.let { return it }
        val prefix = sha256(videoId).take(4)
        val body = getText("${server.trimEnd('/')}/api/branding/$prefix")
        val result = parseBranding(body, videoId, thumbServer)
        if (cache.size > 4000) cache.clear()
        cache[key] = result
        return result
    }

    companion object {
        /** DeArrow thumbnail endpoint with no fixed timestamp: asks the server for a video frame. */
        fun autoThumbnailUrl(thumbServer: String, videoId: String): String =
            "${thumbServer.trimEnd('/')}/api/v1/getThumbnail?videoID=$videoId"

        /** DeArrow marks words that must not be auto-formatted with '>'. */
        fun cleanTitle(t: String): String = t.replace(">", "").trim()

        internal fun parseBranding(body: String?, videoId: String, thumbServer: String): Branding {
            val baseThumb = autoThumbnailUrl(thumbServer, videoId)
            if (body == null) return Branding(title = null, thumbnail = baseThumb)
            val map = json.decodeFromString<Map<String, DaBranding>>(body)
            val b = map[videoId] ?: return Branding(title = null, thumbnail = baseThumb)

            val rankedTitles = b.titles
                .filter { it.locked || it.votes >= 0 }
                .sortedWith(compareByDescending<DaTitle> { it.locked }.thenByDescending { it.votes })
            val title = if (rankedTitles.firstOrNull()?.original == true) {
                null
            } else {
                rankedTitles.firstOrNull { !it.original }?.title?.let(::cleanTitle)?.takeIf { it.isNotEmpty() }
            }

            val rankedThumbs = b.thumbnails
                .filter { it.locked || it.votes >= 0 }
                .sortedWith(compareByDescending<DaThumb> { it.locked }.thenByDescending { it.votes })
            if (rankedThumbs.firstOrNull()?.original == true) {
                return Branding(title = title, thumbnail = null, keepOriginalThumbnail = true)
            }
            val bestTs = rankedThumbs
                .filter { !it.original }
                .mapNotNull { it.timestamp }
                .firstOrNull { it.isFinite() && it >= 1.0 }
            val thumb = if (bestTs != null) {
                "${thumbServer.trimEnd('/')}/api/v1/getThumbnail?videoID=$videoId&time=$bestTs"
            } else {
                baseThumb
            }
            return Branding(title = title, thumbnail = thumb, keepOriginalThumbnail = false)
        }
    }
}

package com.streamtube.app.data.backup

import com.streamtube.app.data.db.AppDatabase
import com.streamtube.app.data.db.BlockedChannel
import com.streamtube.app.data.db.HistoryEntry
import com.streamtube.app.data.db.PlaylistEntity
import com.streamtube.app.data.db.PlaylistVideo
import com.streamtube.app.data.db.SavedPlaylist
import com.streamtube.app.data.db.SearchQuery
import com.streamtube.app.data.db.Subscription
import com.streamtube.app.data.prefs.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader

/** Subscription import and export in the formats other YouTube clients use, plus full backups. */
object SubscriptionFormats {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val channelIdRegex = Regex("UC[0-9A-Za-z_-]{22}")

    enum class Format(val label: String) { NewPipe("NewPipe"), Takeout("YouTube (Google Takeout)"), Opml("OPML"), FreeTube("FreeTube"), StreamTube("Stream Tube backup") }

    fun channelUrl(id: String) = "https://www.youtube.com/channel/$id"

    private fun sub(id: String, name: String, avatar: String? = null) =
        Subscription(channelUrl = channelUrl(id), channelId = id, name = name.ifBlank { id }, avatar = avatar?.takeIf { it.startsWith("http") })

    /** Works out the format from the file's content. */
    fun detect(text: String): Format? {
        val t = text.trimStart('﻿', ' ', '\n', '\r', '\t')
        return when {
            t.startsWith("{") && t.contains("\"streamtube_backup\"") -> Format.StreamTube
            t.startsWith("{") && t.contains("\"subscriptions\"") && t.contains("\"service_id\"") -> Format.NewPipe
            t.startsWith("<") -> Format.Opml
            t.startsWith("{") || t.startsWith("[") -> Format.FreeTube
            channelIdRegex.containsMatchIn(t) -> Format.Takeout
            else -> null
        }
    }

    fun parse(text: String, format: Format): List<Subscription> = when (format) {
        Format.NewPipe -> parseNewPipe(text)
        Format.Takeout -> parseTakeout(text)
        Format.Opml -> parseOpml(text)
        Format.FreeTube -> parseFreeTube(text)
        Format.StreamTube -> FullBackup.parse(text).subscriptions.map { Subscription(it.url, it.id, it.name, it.avatar) }
    }.distinctBy { it.channelId }

    fun parseNewPipe(text: String): List<Subscription> {
        val root = json.parseToJsonElement(text).jsonObject
        return root["subscriptions"]?.jsonArray.orEmpty().mapNotNull { el ->
            val o = el.jsonObject
            if ((o["service_id"]?.jsonPrimitive?.longOrNull ?: 0L) != 0L) return@mapNotNull null
            val url = o["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val id = channelIdRegex.find(url)?.value ?: return@mapNotNull null
            sub(id, o["name"]?.jsonPrimitive?.contentOrNull.orEmpty())
        }
    }

    /** Google Takeout's subscriptions.csv: "Channel Id,Channel Url,Channel Title". */
    fun parseTakeout(text: String): List<Subscription> = text.lineSequence().mapNotNull { line ->
        val cols = splitCsv(line)
        val id = cols.firstNotNullOfOrNull { channelIdRegex.matchEntire(it.trim())?.value } ?: channelIdRegex.find(line)?.value ?: return@mapNotNull null
        val name = cols.getOrNull(2)?.trim().orEmpty()
        sub(id, name)
    }.toList()

    private fun splitCsv(line: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' && quoted && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                ch == ',' && !quoted -> { out += sb.toString(); sb.clear() }
                else -> sb.append(ch)
            }
            i++
        }
        out += sb.toString()
        return out
    }

    fun parseOpml(text: String): List<Subscription> {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(StringReader(text))
        val out = mutableListOf<Subscription>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG || parser.name != "outline") continue
            val xml = parser.getAttributeValue(null, "xmlUrl") ?: parser.getAttributeValue(null, "htmlUrl") ?: continue
            val id = channelIdRegex.find(xml)?.value ?: continue
            val name = parser.getAttributeValue(null, "title") ?: parser.getAttributeValue(null, "text") ?: ""
            out += sub(id, name)
        }
        return out
    }

    /** FreeTube profiles database (one JSON object per line) or its JSON array export. */
    fun parseFreeTube(text: String): List<Subscription> {
        val objects = mutableListOf<JsonElement>()
        runCatching { objects += json.parseToJsonElement(text) }.onFailure {
            text.lineSequence().filter { it.isNotBlank() }.forEach { line -> runCatching { objects += json.parseToJsonElement(line) } }
        }
        val out = mutableListOf<Subscription>()
        fun visit(e: JsonElement) {
            when (e) {
                is JsonArray -> e.forEach(::visit)
                is JsonObject -> {
                    e["subscriptions"]?.let { subs ->
                        if (subs is JsonArray) subs.forEach { s ->
                            val o = s as? JsonObject ?: return@forEach
                            val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                            if (!channelIdRegex.matches(id)) return@forEach
                            out += sub(id, o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(), o["thumbnail"]?.jsonPrimitive?.contentOrNull)
                        }
                    }
                }
                else -> Unit
            }
        }
        objects.forEach(::visit)
        return out
    }

    fun toNewPipe(subs: List<Subscription>): String = buildJsonObject {
        put("app_version", "0.27.0")
        put("app_version_int", 1001)
        put("subscriptions", JsonArray(subs.map { s ->
            buildJsonObject { put("service_id", 0); put("url", s.channelUrl); put("name", s.name) }
        }))
    }.toString()

    fun toOpml(subs: List<Subscription>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<opml version=\"1.1\">\n<head><title>Stream Tube subscriptions</title></head>\n<body>\n")
        append("<outline text=\"YouTube Subscriptions\" title=\"YouTube Subscriptions\">\n")
        for (s in subs) {
            val n = escapeXml(s.name)
            append("<outline text=\"$n\" title=\"$n\" type=\"rss\" xmlUrl=\"https://www.youtube.com/feeds/videos.xml?channel_id=${s.channelId}\"/>\n")
        }
        append("</outline>\n</body>\n</opml>\n")
    }

    fun toTakeoutCsv(subs: List<Subscription>): String = buildString {
        append("Channel Id,Channel Url,Channel Title\n")
        for (s in subs) {
            val name = if (s.name.contains(',') || s.name.contains('"')) "\"" + s.name.replace("\"", "\"\"") + "\"" else s.name
            append("${s.channelId},http://www.youtube.com/channel/${s.channelId},$name\n")
        }
    }

    private fun escapeXml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}

@Serializable
data class BackupChannel(val url: String, val id: String, val name: String, val avatar: String? = null, val at: Long = 0)

@Serializable
data class BackupVideo(val id: String, val title: String, val channelName: String = "", val channelUrl: String = "", val thumbnail: String = "", val durationSec: Long = 0)

@Serializable
data class BackupHistory(val video: BackupVideo, val watchedAt: Long, val positionMs: Long = 0, val count: Int = 1, val isShort: Boolean = false)

@Serializable
data class BackupPlaylist(val id: Long, val name: String, val system: Int = 0, val videos: List<BackupVideo> = emptyList())

@Serializable
data class BackupSaved(val url: String, val name: String, val thumbnail: String? = null, val uploader: String = "", val count: Long = -1)

@Serializable
data class BackupFile(
    @kotlinx.serialization.SerialName("streamtube_backup") val version: Int = 1,
    val createdAt: Long = System.currentTimeMillis(),
    val settings: JsonObject = JsonObject(emptyMap()),
    val subscriptions: List<BackupChannel> = emptyList(),
    val history: List<BackupHistory> = emptyList(),
    val playlists: List<BackupPlaylist> = emptyList(),
    val saved: List<BackupSaved> = emptyList(),
    val searches: List<String> = emptyList(),
    val blocked: List<BackupChannel> = emptyList(),
)

data class RestoreResult(val subscriptions: Int, val history: Int, val playlists: Int, val settings: Boolean)

/** Everything the app stores, in one JSON file. */
object FullBackup {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }

    fun parse(text: String): BackupFile = json.decodeFromString(BackupFile.serializer(), text)

    /** Preferences keep their type: { "name": { "t": "b", "v": true } }. */
    internal fun encodeSettings(values: Map<String, Any>): JsonObject = buildJsonObject {
        for ((k, v) in values) {
            val (t, p) = when (v) {
                is Boolean -> "b" to JsonPrimitive(v)
                is Int -> "i" to JsonPrimitive(v)
                is Long -> "l" to JsonPrimitive(v)
                is Float -> "f" to JsonPrimitive(v)
                is Double -> "f" to JsonPrimitive(v)
                is String -> "s" to JsonPrimitive(v)
                is Set<*> -> "ss" to JsonArray(v.map { JsonPrimitive(it.toString()) })
                else -> continue
            }
            put(k, buildJsonObject { put("t", t); put("v", p) })
        }
    }

    internal fun decodeSettings(o: JsonObject): Map<String, Any?> = o.mapValues { (_, e) ->
        val obj = e as? JsonObject ?: return@mapValues null
        val t = obj["t"]?.jsonPrimitive?.contentOrNull
        val v = obj["v"] ?: return@mapValues null
        when (t) {
            "b" -> v.jsonPrimitive.booleanOrNull
            "i" -> v.jsonPrimitive.longOrNull?.toInt()
            "l" -> v.jsonPrimitive.longOrNull
            "f" -> v.jsonPrimitive.doubleOrNull?.toFloat()
            "s" -> v.jsonPrimitive.contentOrNull
            "ss" -> (v as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }?.toSet()
            else -> null
        }
    }

    suspend fun export(db: AppDatabase, settings: SettingsRepository): String {
        val subs = db.subscriptions().list()
        val history = db.history().recent(100_000)
        val playlists = db.playlists().allPlaylists().map { p ->
            BackupPlaylist(p.id, p.name, p.system, db.playlists().videosList(p.id).map { v ->
                BackupVideo(v.videoId, v.title, v.channelName, v.channelUrl, v.thumbnail, v.durationSec)
            })
        }
        val file = BackupFile(
            settings = encodeSettings(settings.snapshot()),
            subscriptions = subs.map { BackupChannel(it.channelUrl, it.channelId, it.name, it.avatar, it.subscribedAt) },
            history = history.map { h ->
                BackupHistory(BackupVideo(h.videoId, h.title, h.channelName, h.channelUrl, h.thumbnail, h.durationSec), h.watchedAt, h.positionMs, h.watchCount, h.isShort)
            },
            playlists = playlists,
            saved = db.playlists().saved().first().map { BackupSaved(it.url, it.name, it.thumbnail, it.uploader, it.count) },
            searches = db.misc().recentSearches(1000).map { it.query },
            blocked = db.misc().blocked().first().map { BackupChannel(it.url, "", it.name) },
        )
        return json.encodeToString(BackupFile.serializer(), file)
    }

    suspend fun restore(text: String, db: AppDatabase, settings: SettingsRepository): RestoreResult {
        val f = parse(text)
        val newSubs = db.subscriptions().insertAll(f.subscriptions.map {
            Subscription(it.url, it.id, it.name, it.avatar, subscribedAt = it.at.takeIf { at -> at > 0 } ?: System.currentTimeMillis())
        }).count { it != -1L }
        f.history.forEach { h ->
            db.history().upsert(HistoryEntry(h.video.id, h.video.title, h.video.channelName, h.video.channelUrl, h.video.thumbnail, h.video.durationSec, h.watchedAt, h.positionMs, h.count, h.isShort))
        }
        var lists = 0
        for (p in f.playlists) {
            val pid = if (p.system != 0) p.id else db.playlists().insert(PlaylistEntity(name = p.name)).also { lists++ }
            val start = db.playlists().maxPosition(pid) + 1
            val existing = db.playlists().videosList(pid).map { it.videoId }.toSet()
            db.playlists().upsertVideos(p.videos.filter { it.id !in existing }.mapIndexed { i, v ->
                PlaylistVideo(pid, v.id, start + i, title = v.title, channelName = v.channelName, channelUrl = v.channelUrl, thumbnail = v.thumbnail, durationSec = v.durationSec)
            })
        }
        f.saved.forEach { db.playlists().save(SavedPlaylist(it.url, it.name, it.thumbnail, it.uploader, it.count)) }
        f.searches.forEach { db.misc().addSearch(SearchQuery(it)) }
        f.blocked.forEach { db.misc().block(BlockedChannel(it.url, it.name)) }
        val restoredSettings = f.settings.isNotEmpty()
        if (restoredSettings) settings.restore(decodeSettings(f.settings))
        return RestoreResult(newSubs, f.history.size, lists, restoredSettings)
    }
}

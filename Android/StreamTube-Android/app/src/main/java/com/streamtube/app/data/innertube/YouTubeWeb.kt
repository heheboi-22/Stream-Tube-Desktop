package com.streamtube.app.data.innertube

import android.util.Base64
import com.streamtube.app.data.innertube.J.get
import com.streamtube.app.data.model.ContentItem
import com.streamtube.app.data.model.VideoItem
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.ByteArrayOutputStream

/** YouTube's search filters, as the official app's "Search filters" sheet offers them. */
data class SearchFilters(
    /** 0 relevance, 1 rating, 2 upload date, 3 view count */
    val sort: Int = 0,
    /** 0 any, 1 last hour, 2 today, 3 this week, 4 this month, 5 this year */
    val date: Int = 0,
    /** 0 any, 1 video, 2 channel, 3 playlist, 4 movie */
    val type: Int = 0,
    /** 0 any, 1 under 4 minutes, 2 over 20 minutes, 3 4–20 minutes */
    val duration: Int = 0,
    val live: Boolean = false,
    val fourK: Boolean = false,
    val hd: Boolean = false,
    val subtitles: Boolean = false,
    val creativeCommons: Boolean = false,
    val hdr: Boolean = false,
) {
    val isDefault: Boolean get() = this == SearchFilters()
    val activeCount: Int get() = listOf(sort != 0, date != 0, type != 0, duration != 0, live, fourK, hd, subtitles, creativeCommons, hdr).count { it }

    /** The protobuf `params` youtube.com sends for these filters (port of the desktop's SearchFilter::encode). */
    fun encode(): String? {
        if (isDefault) return null
        fun ByteArrayOutputStream.varint(value: Long) {
            var v = value
            while (true) {
                val b = (v and 0x7f).toInt()
                v = v ushr 7
                if (v == 0L) { write(b); return }
                write(b or 0x80)
            }
        }
        fun ByteArrayOutputStream.field(num: Int, v: Long) { varint((num shl 3).toLong()); varint(v) }
        val filters = ByteArrayOutputStream().apply {
            if (date > 0) field(1, date.toLong())
            if (type > 0) field(2, type.toLong())
            if (duration > 0) field(3, duration.toLong())
            if (hd) field(4, 1)
            if (subtitles) field(5, 1)
            if (creativeCommons) field(6, 1)
            if (live) field(8, 1)
            if (fourK) field(14, 1)
            if (hdr) field(25, 1)
        }.toByteArray()
        val out = ByteArrayOutputStream().apply {
            if (sort > 0) field(1, sort.toLong())
            if (filters.isNotEmpty()) { varint(((2 shl 3) or 2).toLong()); varint(filters.size.toLong()); write(filters) }
        }
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}

/** A comment as youtube.com's comment section describes it. */
data class WebComment(
    val id: String,
    val author: String,
    val authorChannelId: String?,
    val authorAvatar: String?,
    val text: String,
    val published: String,
    val likes: String,
    val replyCount: String,
    val repliesToken: String?,
    val isCreator: Boolean,
    val verified: Boolean,
    val pinned: Boolean,
    val hearted: Boolean,
    /** A GIF or picture posted with the comment, and its width / height. */
    val image: Pair<String, Float>?,
    val liked: Boolean,
    val likeActions: List<String>,
    val unlikeActions: List<String>,
    val replyParams: String?,
    /** Present on the signed-in user's own comments: how YouTube edits it. */
    val edit: CommentEdit? = null,
    /** Present on the signed-in user's own comments: the delete action. */
    val deleteActions: List<String> = emptyList(),
)

/** An edit command as YouTube sends it with a comment: where to post, and the params to post with. */
data class CommentEdit(val apiPath: String, val paramsKey: String, val params: String, val isReply: Boolean)

class CommentPage(
    val comments: List<WebComment>,
    val continuation: String?,
    val countText: String?,
    val sortTopToken: String?,
    val sortNewToken: String?,
    /** Present when the request was signed in and the account may comment. */
    val createParams: String?,
)

/** What a watch page's `next` response says about its comment section. */
class CommentsEntry(val token: String?, val sortTop: String?, val sortNew: String?)

class ChannelHome(val featured: VideoItem?, val shelves: List<Shelf>)

/** Requests that NewPipeExtractor doesn't cover, ported from the desktop app. */
object YouTubeWeb {
    suspend fun search(query: String, filters: SearchFilters, auth: InnerTubeAuth? = null): ItemPage {
        val r = InnerTube.call("search", auth = auth) {
            put("query", query)
            filters.encode()?.let { put("params", it) }
        }
        return Items.collect(r["contents"])
    }

    suspend fun searchMore(token: String): ItemPage {
        val r = InnerTube.call("search") { put("continuation", token) }
        return Items.collect(r["onResponseReceivedCommands"])
    }

    /**
     * The Shorts player's feed: a varied sequence, or one that follows on from [seed] (a Short the
     * user watched). Items carry ids only; the player fills in the rest.
     */
    suspend fun shortsFeed(token: String?, seed: String?, auth: InnerTubeAuth? = null): Pair<List<VideoItem>, String?> {
        val first = ArrayList<VideoItem>()
        val seq = token ?: if (seed != null) {
            val id = seed.toByteArray()
            Base64.encodeToString(byteArrayOf(0x0a, id.size.toByte()) + id, Base64.URL_SAFE or Base64.NO_WRAP)
        } else {
            val r = InnerTube.call("reel/reel_item_watch", auth = auth) {
                put("params", "CA8%3D")
                put("disablePlayerResponse", true)
                put("inputType", "REEL_WATCH_INPUT_TYPE_SEEDLESS")
            }
            if (!J.isAd(r["replacementEndpoint"])) J.s(r, "/replacementEndpoint/reelWatchEndpoint/videoId")?.takeIf { it.isNotEmpty() }?.let { first += short(it) }
            J.str(r["sequenceContinuation"]) ?: throw java.io.IOException("YouTube sent no Shorts")
        }
        val s = InnerTube.call("reel/reel_watch_sequence", auth = auth) { put("sequenceParams", seq) }
        // Sponsored Shorts come in the same sequence, marked as ads: leave them out.
        val ids = J.arr(s["entries"]).filterNot { J.isAd(it) }.mapNotNull { J.s(it, "/command/reelWatchEndpoint/videoId") }
        val items = (first + ids.map(::short)).distinctBy { it.id }
        return items to J.s(s, "/continuationEndpoint/continuationCommand/token")
    }

    private fun short(id: String) = VideoItem(id = id, title = "", thumbnail = "https://i.ytimg.com/vi/$id/oar2.jpg", isShort = true)

    /** A watch page's related videos (its "Up next" column): far cheaper than a full video lookup. */
    suspend fun related(videoId: String): List<ContentItem> {
        val r = InnerTube.call("next") { put("videoId", videoId) }
        val column = J.at(r, "/contents/twoColumnWatchNextResults/secondaryResults") ?: return emptyList()
        return Items.collect(column).items
    }

    /** A channel's avatar, from its page header. */
    suspend fun channelAvatar(channelUrl: String): String? {
        val id = channelUrl.substringAfter("/channel/", "").substringBefore('/').substringBefore('?').takeIf { it.startsWith("UC") }
            ?: J.str(J.find(InnerTube.call("navigation/resolve_url") { put("url", channelUrl) }, "browseEndpoint")["browseId"])
            ?: return null
        val page = InnerTube.call("browse") { put("browseId", id) }
        val header = page["header"] ?: page["metadata"]
        val avatar = J.findAll(header, "avatarViewModel").firstOrNull()?.let { it["image"] }
            ?: J.find(header, "avatar")
            ?: J.at(page, "/metadata/channelMetadataRenderer/avatar")
        return J.smallThumb(avatar)
    }

    /** A channel's Home tab. */
    suspend fun channelHome(channelId: String): ChannelHome {
        val r = InnerTube.call("browse") { put("browseId", channelId) }
        val tabs = J.arr(J.at(r, "/contents/twoColumnBrowseResultsRenderer/tabs"))
        val selected = tabs.mapNotNull { it["tabRenderer"] }.firstOrNull { J.bool(it["selected"]) == true }
        val (featured, shelves) = Items.shelves(selected["content"])
        return ChannelHome(featured, shelves)
    }

    /** Where a video's comments start, and the Top / Newest sort tokens. */
    suspend fun commentsEntry(videoId: String, auth: InnerTubeAuth? = null): CommentsEntry {
        val r = InnerTube.call("next", auth = auth) { put("videoId", videoId) }
        val section = J.findAll(r["contents"], "itemSectionRenderer").firstOrNull { J.str(it["sectionIdentifier"]) == "comment-item-section" }
        val token = Items.continuationToken(J.at(section, "/contents/0/continuationItemRenderer"))
        val menu = J.arr(J.find(r["engagementPanels"], "sortFilterSubMenuRenderer")["subMenuItems"])
        fun tok(i: Int) = J.s(menu.getOrNull(i), "/serviceEndpoint/continuationCommand/token")
        return CommentsEntry(token, tok(0), tok(1))
    }

    suspend fun comments(token: String, auth: InnerTubeAuth? = null): CommentPage =
        parseComments(InnerTube.call("next", auth = auth) { put("continuation", token) })

    /** Posts a comment; returns it as YouTube now shows it, when the answer includes it. */
    suspend fun postComment(auth: InnerTubeAuth, params: String, text: String): WebComment? {
        val r = InnerTube.call("comment/create_comment", auth = auth) {
            put("createCommentParams", params)
            put("commentText", text.trim())
        }
        checkAccepted(r, "YouTube didn't accept the comment")
        return parseComments(r).comments.firstOrNull()
    }

    /** Replies with the reply button's params; older params go through create_comment (as on the desktop). */
    suspend fun postReply(auth: InnerTubeAuth, params: String, text: String): WebComment? {
        // Only a rejection (HTTP 400) falls back; a lost answer must not post the reply twice.
        val r = try {
            InnerTube.call("comment/create_comment_reply", auth = auth) {
                put("createReplyParams", params)
                put("commentText", text.trim())
            }
        } catch (e: InnerTube.ApiException) {
            if (e.status == 400) return postComment(auth, params, text) else throw e
        }
        checkAccepted(r, "YouTube didn't accept the reply")
        return parseComments(r).comments.firstOrNull()
    }

    private fun checkAccepted(r: JsonElement, message: String) {
        val status = J.str(r["actionResult"]["status"])
        if (r["error"] != null || (status != null && status != "STATUS_SUCCEEDED")) {
            val why = J.optText(J.find(r["actionResult"], "feedbackText") ?: J.find(r["actionResult"], "text"))
            throw java.io.IOException(why ?: message)
        }
    }

    suspend fun reactToComment(auth: InnerTubeAuth, actions: List<String>) {
        require(actions.isNotEmpty()) { "This comment can't be liked" }
        InnerTube.call("comment/perform_comment_action", auth = auth) { putJsonArray("actions") { actions.forEach { add(it) } } }
    }

    /** Parses a comments page (port of the desktop's parse_comments). */
    fun parseComments(r: JsonElement): CommentPage {
        val payloads = HashMap<String, JsonElement>()
        val states = HashMap<String, JsonElement>()
        val surfaces = HashMap<String, JsonElement>()
        val commentSurfaces = HashMap<String, JsonElement>()
        val everything = HashMap<String, JsonElement>()
        for (m in J.arr(J.at(r, "/frameworkUpdates/entityBatchUpdate/mutations"))) {
            val key = J.str(m["entityKey"]).orEmpty()
            val p = m["payload"] ?: continue
            everything[key] = p
            p["commentEntityPayload"]?.let { payloads[key] = it }
            p["engagementToolbarStateEntityPayload"]?.let { states[key] = it }
            p["engagementToolbarSurfaceEntityPayload"]?.let { surfaces[key] = it }
            p["commentSurfaceEntityPayload"]?.let { commentSurfaces[key] = it }
        }
        val list = ArrayList<JsonElement>()
        for (k in listOf("onResponseReceivedEndpoints", "onResponseReceivedActions")) for (e in J.arr(r[k])) {
            for (kind in listOf("reloadContinuationItemsCommand", "appendContinuationItemsAction")) list += J.arr(J.at(e, "/$kind/continuationItems"))
        }
        // A create_comment / create_comment_reply answer carries the new comment in its actions.
        for (a in J.arr(r["actions"])) for (kind in listOf("createCommentAction", "createCommentReplyAction")) {
            J.at(a, "/$kind/contents")?.let { list += it }
        }
        val comments = ArrayList<WebComment>()
        var continuation: String? = null
        var countText: String? = null
        var createParams: String? = null
        var sortTop: String? = null
        var sortNew: String? = null
        for (it in list) {
            it["commentsHeaderRenderer"]?.let { h ->
                countText = J.optText(h["countText"])
                createParams = J.str(J.find(h["createRenderer"], "createCommentEndpoint")["createCommentParams"])?.takeIf { p -> p.isNotEmpty() }
                val sub = J.arr(J.at(h, "/sortMenu/sortFilterSubMenuRenderer/subMenuItems"))
                sortTop = J.s(sub.getOrNull(0), "/serviceEndpoint/continuationCommand/token")
                sortNew = J.s(sub.getOrNull(1), "/serviceEndpoint/continuationCommand/token")
            }
            val thread = it["commentThreadRenderer"]
            val vm = thread?.get("commentViewModel")?.let { c -> c["commentViewModel"] ?: c } ?: it["commentViewModel"]
            if (vm != null) {
                val p = payloads[J.str(vm["commentKey"]).orEmpty()]
                if (p != null) {
                    val props = p["properties"]
                    val author = p["author"]
                    val toolbar = p["toolbar"]
                    val state = states[J.str(vm["toolbarStateKey"]).orEmpty()]
                    val heart = J.str(state["heartState"]).orEmpty()
                    val liked = J.str(state["likeState"]) == "TOOLBAR_LIKE_STATE_LIKED"
                    val surface = surfaces[J.str(vm["toolbarSurfaceKey"]).orEmpty()]
                    val attachment = commentSurfaces[J.str(vm["commentSurfaceKey"]).orEmpty()]
                        ?.let { J.at(it, "/imageAttachmentViewModel/commentImageAttachmentViewModel") }
                    val image = attachment?.let { a ->
                        val url = J.s(a, "/image/sources/0/url") ?: return@let null
                        url to (J.double(a["aspectRatio"])?.toFloat() ?: 1f).coerceIn(0.2f, 5f)
                    }
                    val repliesToken = J.arr(J.at(thread, "/replies/commentRepliesRenderer/contents"))
                        .firstNotNullOfOrNull { c -> c["continuationItemRenderer"] }?.let(Items::continuationToken)
                    // Everything the comment points to, where its own menu (Edit / Delete) may be.
                    val ownNodes = listOf(vm, thread?.get("actionMenu"), p) +
                        (vm as JsonObject).filterKeys { k -> k.endsWith("Key") }.values.mapNotNull { k -> J.str(k)?.let(everything::get) }
                    val likedCount = J.s(toolbar, "/likeCountLiked").orEmpty().trim()
                    val notLikedCount = J.s(toolbar, "/likeCountNotliked").orEmpty().trim()
                    comments += WebComment(
                        id = J.s(props, "/commentId").orEmpty(),
                        author = J.s(author, "/displayName").orEmpty(),
                        authorChannelId = J.s(author, "/channelId"),
                        authorAvatar = J.s(author, "/avatarThumbnailUrl"),
                        text = J.s(props, "/content/content").orEmpty(),
                        published = J.s(props, "/publishedTime").orEmpty(),
                        likes = if (liked) likedCount else notLikedCount,
                        replyCount = J.s(toolbar, "/replyCount").orEmpty(),
                        repliesToken = repliesToken,
                        isCreator = J.bool(author["isCreator"]) == true,
                        verified = J.bool(author["isVerified"]) == true,
                        pinned = vm["pinnedText"] != null,
                        hearted = heart.contains("HEARTED") && !heart.contains("UNHEARTED"),
                        image = image,
                        liked = liked,
                        likeActions = actions(surface["likeCommand"]),
                        unlikeActions = actions(surface["unlikeCommand"]),
                        replyParams = surface["replyCommand"]?.let { c ->
                            J.str(J.find(c, "createCommentReplyEndpoint")["createReplyParams"])
                                ?: J.str(J.find(c, "createCommentEndpoint")["createCommentParams"])
                        }?.takeIf { s -> s.isNotEmpty() },
                        edit = editCommand(ownNodes),
                        deleteActions = deleteActions(ownNodes),
                    )
                }
            }
            it["continuationItemRenderer"]?.let { c -> continuation = Items.continuationToken(c) }
        }
        return CommentPage(comments, continuation, countText, sortTop, sortNew, createParams)
    }

    /** Posts an edited text with the comment's own edit command. */
    suspend fun editComment(auth: InnerTubeAuth, edit: CommentEdit, text: String) {
        val r = InnerTube.call(edit.apiPath, auth = auth) {
            put(edit.paramsKey, edit.params)
            put(if (edit.isReply) "replyText" else "commentText", text.trim())
        }
        checkAccepted(r, "YouTube didn't accept the edit")
    }

    suspend fun deleteComment(auth: InnerTubeAuth, actions: List<String>) {
        require(actions.isNotEmpty()) { "This comment can't be deleted" }
        val r = InnerTube.call("comment/perform_comment_action", auth = auth) { putJsonArray("actions") { actions.forEach { add(it) } } }
        checkAccepted(r, "YouTube didn't delete the comment")
    }

    /**
     * Finds an edit command among a comment's nodes: an endpoint named like updateCommentEndpoint /
     * updateCommentReplyEndpoint holding its params. The API path comes from the command's own
     * metadata when YouTube sends it.
     */
    internal fun editCommand(nodes: List<JsonElement?>): CommentEdit? {
        fun search(e: JsonElement?, apiUrl: String?): CommentEdit? {
            when (e) {
                is kotlinx.serialization.json.JsonObject -> {
                    val url = J.s(e, "/commandMetadata/webCommandMetadata/apiUrl") ?: apiUrl
                    for ((k, v) in e) {
                        val lk = k.lowercase()
                        if (lk.startsWith("update") && lk.endsWith("endpoint") && (lk.contains("comment") || lk.contains("reply")) && v is kotlinx.serialization.json.JsonObject) {
                            val (pk, pv) = v.entries.firstOrNull { (pk, pv) -> pk.endsWith("Params") && J.str(pv)?.isNotEmpty() == true }?.let { it.key to J.str(it.value)!! } ?: continue
                            val reply = lk.contains("reply")
                            val path = url?.removePrefix("/youtubei/v1/") ?: if (reply) "comment/update_comment_reply" else "comment/update_comment"
                            return CommentEdit(path, pk, pv, reply)
                        }
                    }
                    for ((_, v) in e) search(v, url)?.let { return it }
                }
                is kotlinx.serialization.json.JsonArray -> for (v in e) search(v, apiUrl)?.let { return it }
                else -> Unit
            }
            return null
        }
        return nodes.firstNotNullOfOrNull { search(it, null) }
    }

    /** Finds the comment's Delete menu item (marked by its DELETE icon) and its action tokens. */
    internal fun deleteActions(nodes: List<JsonElement?>): List<String> {
        fun isDeleteIcon(o: kotlinx.serialization.json.JsonObject): Boolean {
            val icon = J.s(o, "/icon/iconType") ?: J.s(o, "/leadingImage/sources/0/clientResource/imageName") ?: J.s(o, "/iconName")
            return icon?.uppercase()?.contains("DELETE") == true
        }
        fun search(e: JsonElement?): List<String> {
            when (e) {
                is kotlinx.serialization.json.JsonObject -> {
                    if (isDeleteIcon(e)) actions(e).takeIf { it.isNotEmpty() }?.let { return it }
                    for ((_, v) in e) search(v).takeIf { it.isNotEmpty() }?.let { return it }
                }
                is kotlinx.serialization.json.JsonArray -> for (v in e) search(v).takeIf { it.isNotEmpty() }?.let { return it }
                else -> Unit
            }
            return emptyList()
        }
        return nodes.firstNotNullOfOrNull { n -> search(n).takeIf { it.isNotEmpty() } } ?: emptyList()
    }

    private fun actions(node: JsonElement?): List<String> {
        val ep = J.find(node, "performCommentActionEndpoint") ?: return emptyList()
        val many = J.arr(ep["actions"]).mapNotNull { J.str(it) }
        return many.ifEmpty { listOfNotNull(J.str(ep["action"])) }
    }

}

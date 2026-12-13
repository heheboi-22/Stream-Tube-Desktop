package com.streamtube.app.ui.screens.comments

import androidx.compose.runtime.Immutable
import com.streamtube.app.AppContainer
import com.streamtube.app.data.innertube.InnerTube
import com.streamtube.app.data.innertube.InnerTubeAuth
import com.streamtube.app.data.innertube.WebComment
import com.streamtube.app.data.innertube.YouTubeWeb
import com.streamtube.app.ui.components.parseTimestamp
import com.streamtube.app.ui.describe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class CommentSort(val label: String) { Top("Top"), Timed("Timed"), Newest("Newest") }

@Immutable
data class CommentsUi(
    val sort: CommentSort = CommentSort.Top,
    val items: List<WebComment> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val moreError: String? = null,
    val endReached: Boolean = false,
    val loaded: Boolean = false,
    val disabled: Boolean = false,
    val countText: String? = null,
    /** Signed in with a session YouTube lets comment. */
    val canComment: Boolean = false,
    val signedIn: Boolean = false,
    /** Comments that mention a time in the video, by that time (seconds). */
    val timed: List<Pair<Long, WebComment>> = emptyList(),
    val timedLoading: Boolean = false,
    /** Ids of comments this account wrote in this session (their own menu applies). */
    val mine: Set<String> = emptySet(),
)

@Immutable
data class RepliesUi(val items: List<WebComment> = emptyList(), val loading: Boolean = false, val next: String? = null, val error: String? = null)

/**
 * One video's comment section, read and written the way youtube.com does it: sorting, replies,
 * posting, editing and deleting your own comments, and liking comments.
 */
class CommentsController(private val scope: CoroutineScope, private val c: AppContainer, val videoId: String) {
    private val _state = MutableStateFlow(CommentsUi(signedIn = c.account.signedIn))
    val state: StateFlow<CommentsUi> = _state.asStateFlow()
    private val _replies = MutableStateFlow<Map<String, RepliesUi>>(emptyMap())
    val replies: StateFlow<Map<String, RepliesUi>> = _replies.asStateFlow()

    private var createParams: String? = null
    private var sortTop: String? = null
    private var sortNew: String? = null
    private var next: String? = null
    private var job: Job? = null
    private var timedJob: Job? = null
    /** The sign-in the list was read with; null when it failed and the list was read signed out. */
    private var listAuth: InnerTubeAuth? = null
    /** The order the list was read in (Timed reads the Top order). */
    private var listOrder = CommentSort.Top

    fun load(refresh: Boolean = false) {
        val s = _state.value
        if (!refresh && (s.loaded || s.loading)) return
        job?.cancel()
        _state.update { it.copy(loading = it.items.isEmpty(), error = null, moreError = null, signedIn = c.account.signedIn) }
        job = scope.launch {
            try {
                val auth = c.account.commentAuth()
                val entry = signedInOrNot(auth) { a -> YouTubeWeb.commentsEntry(videoId, a) }
                sortTop = entry.sortTop ?: sortTop
                sortNew = entry.sortNew ?: sortNew
                val newest = _state.value.sort == CommentSort.Newest && sortNew != null
                val token = if (newest) sortNew else entry.token
                listOrder = if (newest) CommentSort.Newest else CommentSort.Top
                if (token == null) {
                    _state.update { it.copy(loading = false, loaded = true, disabled = true, items = emptyList(), endReached = true) }
                    return@launch
                }
                val page = YouTubeWeb.comments(token, listAuth)
                createParams = page.createParams ?: createParams
                sortTop = page.sortTopToken ?: sortTop
                sortNew = page.sortNewToken ?: sortNew
                next = page.continuation
                _state.update {
                    it.copy(
                        items = page.comments.distinctBy { x -> x.id }, loading = false, loaded = true, disabled = false,
                        endReached = page.continuation == null, countText = page.countText?.replace(Regex("\\s*[Cc]omments?$"), "") ?: it.countText,
                        canComment = createParams != null && listAuth != null,
                    )
                }
                if (_state.value.sort == CommentSort.Timed) buildTimed()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = describe(e)) }
            }
        }
    }

    /** Reads with the sign-in; if YouTube refuses it, reads signed out so comments still show. */
    private suspend fun <T> signedInOrNot(auth: InnerTubeAuth?, block: suspend (InnerTubeAuth?) -> T): T {
        if (auth != null) {
            try {
                return block(auth).also { listAuth = auth }
            } catch (e: InnerTube.ApiException) {
                if (e.status != 401 && e.status != 403 && e.status != 400) throw e
            }
        }
        listAuth = null
        return block(null)
    }

    fun loadMore() {
        val s = _state.value
        val token = next
        if (s.loading || s.loadingMore || s.endReached || token == null || s.moreError != null) return
        _state.update { it.copy(loadingMore = true) }
        job = scope.launch {
            try {
                val page = YouTubeWeb.comments(token, listAuth)
                next = page.continuation
                _state.update {
                    val ids = it.items.mapTo(HashSet()) { x -> x.id }
                    it.copy(items = it.items + page.comments.filter { x -> ids.add(x.id) }, loadingMore = false, endReached = page.continuation == null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loadingMore = false, moreError = describe(e)) }
            }
        }
    }

    fun retryMore() {
        _state.update { it.copy(moreError = null) }
        loadMore()
    }

    fun setSort(sort: CommentSort) {
        if (sort == _state.value.sort) return
        _state.update { it.copy(sort = sort) }
        val s = _state.value
        when {
            !s.loaded -> load()
            s.disabled -> Unit
            sort == CommentSort.Timed -> buildTimed()
            sort == listOrder -> Unit
            else -> reloadSorted(sort)
        }
    }

    private fun reloadSorted(sort: CommentSort) {
        val token = (if (sort == CommentSort.Newest) sortNew else sortTop) ?: run { load(refresh = true); return }
        listOrder = sort
        job?.cancel()
        _replies.value = emptyMap()
        _state.update { it.copy(loading = true, items = emptyList(), error = null, moreError = null, endReached = false) }
        job = scope.launch {
            try {
                val page = YouTubeWeb.comments(token, listAuth)
                next = page.continuation
                createParams = page.createParams ?: createParams
                _state.update { it.copy(items = page.comments, loading = false, loaded = true, endReached = page.continuation == null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = describe(e)) }
            }
        }
    }

    /** Reads a few pages of top comments and keeps those that mention a time, like the desktop app's timed view. */
    private fun buildTimed() {
        timedJob?.cancel()
        _state.update { it.copy(timedLoading = true) }
        timedJob = scope.launch {
            val found = LinkedHashMap<String, Pair<Long, WebComment>>()
            fun scan(list: List<WebComment>) = list.forEach { cm -> timestampOf(cm.text)?.let { t -> found.putIfAbsent(cm.id, t to cm) } }
            if (listOrder == CommentSort.Top) scan(_state.value.items)
            var token = sortTop?.takeIf { _state.value.sort == CommentSort.Timed }
            var pages = 0
            try {
                while (token != null && pages < 6) {
                    val page = YouTubeWeb.comments(token, listAuth)
                    scan(page.comments)
                    token = page.continuation
                    pages++
                    _state.update { it.copy(timed = found.values.sortedBy { p -> p.first }) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Whatever was found so far is still shown.
            }
            _state.update { it.copy(timed = found.values.sortedBy { p -> p.first }, timedLoading = false) }
        }
    }

    fun loadReplies(comment: WebComment) {
        val existing = _replies.value[comment.id]
        val token = existing?.next ?: comment.repliesToken ?: return
        if (existing?.loading == true) return
        _replies.update { it + (comment.id to (existing ?: RepliesUi()).copy(loading = true, error = null)) }
        scope.launch {
            try {
                val page = YouTubeWeb.comments(token, listAuth)
                _replies.update { m ->
                    val cur = m[comment.id] ?: RepliesUi()
                    m + (comment.id to cur.copy(items = (cur.items + page.comments).distinctBy { it.id }, loading = false, next = page.continuation))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _replies.update { m -> m + (comment.id to (m[comment.id] ?: RepliesUi()).copy(loading = false, error = describe(e))) }
            }
        }
    }

    fun collapseReplies(comment: WebComment) = _replies.update { it - comment.id }

    // ─────────────── writing ───────────────

    private suspend fun writer(): InnerTubeAuth = listAuth ?: c.account.commentAuth() ?: throw java.io.IOException("Sign in to comment")

    /** Posts a top-level comment and shows it first. */
    suspend fun post(text: String) {
        val params = createParams ?: throw java.io.IOException("YouTube doesn't allow comments here with this sign-in")
        val made = YouTubeWeb.postComment(writer(), params, text) ?: placeholder(text)
        _state.update { it.copy(items = listOf(made) + it.items, mine = it.mine + made.id) }
    }

    suspend fun reply(parent: WebComment, text: String) {
        val params = parent.replyParams ?: throw java.io.IOException("You can't reply to this comment")
        val made = YouTubeWeb.postReply(writer(), params, text) ?: placeholder(text)
        _replies.update { m ->
            val cur = m[parent.id] ?: RepliesUi()
            m + (parent.id to cur.copy(items = cur.items + made))
        }
        _state.update { it.copy(mine = it.mine + made.id) }
    }

    suspend fun edit(comment: WebComment, text: String) {
        val edit = comment.edit ?: throw java.io.IOException("This comment can't be edited")
        YouTubeWeb.editComment(writer(), edit, text)
        replace(comment.id) { it.copy(text = text.trim(), published = it.published.removeSuffix(" (edited)") + " (edited)") }
    }

    suspend fun delete(comment: WebComment) {
        YouTubeWeb.deleteComment(writer(), comment.deleteActions)
        _state.update { s -> s.copy(items = s.items.filterNot { it.id == comment.id }, timed = s.timed.filterNot { it.second.id == comment.id }) }
        _replies.update { m -> m.mapValues { (_, r) -> r.copy(items = r.items.filterNot { it.id == comment.id }) } - comment.id }
    }

    /** Likes or unlikes a comment, showing the change straight away and undoing it if YouTube refuses. */
    fun toggleLike(comment: WebComment, onError: (String) -> Unit) {
        val liking = !comment.liked
        val actions = if (liking) comment.likeActions else comment.unlikeActions
        if (actions.isEmpty()) { onError("Sign in to like comments"); return }
        replace(comment.id) { it.copy(liked = liking, likes = bump(it.likes, if (liking) 1 else -1)) }
        scope.launch {
            try {
                YouTubeWeb.reactToComment(writer(), actions)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                replace(comment.id) { comment }
                onError(describe(e))
            }
        }
    }

    private fun replace(id: String, f: (WebComment) -> WebComment) {
        _state.update { s -> s.copy(items = s.items.map { if (it.id == id) f(it) else it }, timed = s.timed.map { (t, x) -> t to if (x.id == id) f(x) else x }) }
        _replies.update { m -> m.mapValues { (_, r) -> r.copy(items = r.items.map { if (it.id == id) f(it) else it }) } }
    }

    private suspend fun placeholder(text: String): WebComment {
        val me = c.account.web.value ?: c.account.tv.value
        return WebComment(
            id = "local-" + System.nanoTime(), author = me?.handle ?: me?.name ?: "You", authorChannelId = null, authorAvatar = me?.avatar,
            text = text.trim(), published = "Just now", likes = "", replyCount = "", repliesToken = null, isCreator = false,
            verified = false, pinned = false, hearted = false, image = null, liked = false, likeActions = emptyList(),
            unlikeActions = emptyList(), replyParams = null,
        )
    }

    companion object {
        private val stamp = Regex("""(?<![\d:])(?:\d{1,2}:)?\d{1,2}:\d{2}(?![\d:])""")

        /** The first time a comment mentions, in seconds. */
        fun timestampOf(text: String): Long? = stamp.find(text)?.value?.let(::parseTimestamp)

        /** "12" + 1 = "13"; counts YouTube abbreviates ("1.2K") are left as they are. */
        internal fun bump(likes: String, by: Int): String {
            val n = likes.trim().ifEmpty { "0" }.toIntOrNull() ?: return likes
            return (n + by).coerceAtLeast(0).let { if (it == 0) "" else it.toString() }
        }
    }
}

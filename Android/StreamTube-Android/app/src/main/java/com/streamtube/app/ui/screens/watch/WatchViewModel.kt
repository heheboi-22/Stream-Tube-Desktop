package com.streamtube.app.ui.screens.watch

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.streamtube.app.AppContainer
import com.streamtube.app.data.CallToAction
import com.streamtube.app.data.CallsToAction
import com.streamtube.app.data.Rating
import com.streamtube.app.data.db.AppDatabase
import com.streamtube.app.data.prefs.K
import com.streamtube.app.data.services.Votes
import com.streamtube.app.ui.describe
import com.streamtube.app.ui.screens.comments.CommentsController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Per-video extras around the player: rating, votes, comments, calls to action and library state. */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchViewModel(private val c: AppContainer) : ViewModel() {
    private val videoId = c.player.state.map { it.current?.id }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _votes = MutableStateFlow<Votes?>(null)
    val votes: StateFlow<Votes?> = _votes.asStateFlow()

    private val _comments = MutableStateFlow<CommentsController?>(null)
    /** The current video's comment section. */
    val comments: StateFlow<CommentsController?> = _comments.asStateFlow()

    private val _liveChat = MutableStateFlow<LiveChatController?>(null)
    /** The chat of the current video when it is a live stream. */
    val liveChat: StateFlow<LiveChatController?> = _liveChat.asStateFlow()

    private val _endScreen = MutableStateFlow<List<com.streamtube.app.data.innertube.EndScreenElement>>(emptyList())
    /** The creator's end screen cards for the current video. */
    val endScreen: StateFlow<List<com.streamtube.app.data.innertube.EndScreenElement>> = _endScreen.asStateFlow()
    private var endScreenFor: String? = null

    private val _cues = MutableStateFlow<List<CallToAction>>(emptyList())
    /** When the creator asks to like or subscribe, read from the captions. */
    val callsToAction: StateFlow<List<CallToAction>> = _cues.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    val subscribed = c.player.state.map { it.details?.channelUrl }.distinctUntilChanged()
        .flatMapLatest { url -> if (url.isNullOrBlank()) flowOf(false) else c.library.isSubscribed(url) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val rating: StateFlow<Rating> = videoId.flatMapLatest { id -> if (id == null) flowOf(Rating.None) else c.engagement.rating(id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Rating.None)

    val inWatchLater = videoId.flatMapLatest { id -> if (id == null) flowOf(false) else c.library.inPlaylist(AppDatabase.WATCH_LATER, id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    init {
        viewModelScope.launch {
            videoId.collect { id ->
                _votes.value = null
                _endScreen.value = emptyList()
                _comments.value = id?.let { CommentsController(viewModelScope, c, it) }
                if (id == null) return@collect
                val s = c.settings.current
                if (s.rydEnabled) launch { _votes.value = runCatching { c.dislikes.votes(id) }.getOrNull() }
                if (!s.hideComments) _comments.value?.load()
            }
        }
        viewModelScope.launch {
            c.player.state.map { d -> d.details?.takeIf { it.isLive }?.let { it.id to it.channelUrl } }.distinctUntilChanged().collect { live ->
                _liveChat.value?.stop()
                _liveChat.value = live?.takeIf { !c.settings.current.hideComments }?.let { (id, url) ->
                    LiveChatController(viewModelScope, c, id, url).also { it.start() }
                }
            }
        }
        // End screens only matter in a video's last seconds: read them once it gets close.
        viewModelScope.launch {
            c.player.progress.collect { p ->
                val s = c.player.state.value
                val d = s.details ?: return@collect
                if (d.isLive || s.offline || !c.settings.current.showEndScreens || d.id == endScreenFor) return@collect
                if (p.durationMs <= 0 || p.positionMs < p.durationMs - 45_000) return@collect
                endScreenFor = d.id
                launch {
                    val cards = runCatching { com.streamtube.app.data.innertube.EndScreen.fetch(d.id) }.getOrDefault(emptyList())
                    if (c.player.state.value.current?.id == d.id) _endScreen.value = cards
                }
            }
        }
        // Captions arrive with the details; look for "like and subscribe" in them.
        viewModelScope.launch {
            c.player.state.map { it.details }.distinctUntilChanged { a, b -> a?.id == b?.id }.collect { d ->
                _cues.value = emptyList()
                val track = d?.let { CallsToAction.pickTrack(it.captions) } ?: return@collect
                _cues.value = runCatching { CallsToAction.load(track) }.getOrDefault(emptyList())
            }
        }
    }

    fun toggleSubscribe() {
        val d = c.player.state.value.details ?: return
        val on = !subscribed.value
        viewModelScope.launch { c.engagement.subscribe(d.channelUrl, d.channelName, d.channelAvatar, on)?.let { _messages.tryEmit(it) } }
    }

    fun toggleLike() = rate(if (rating.value == Rating.Liked) Rating.None else Rating.Liked)

    fun toggleDislike() = rate(if (rating.value == Rating.Disliked) Rating.None else Rating.Disliked)

    private fun rate(to: Rating) {
        val d = c.player.state.value.details ?: return
        viewModelScope.launch { c.engagement.rate(d.toVideoItem(), to)?.let { _messages.tryEmit(it) } }
    }

    fun toggleWatchLater(v: com.streamtube.app.data.model.VideoItem) {
        viewModelScope.launch { c.library.toggleWatchLater(v) }
    }
}

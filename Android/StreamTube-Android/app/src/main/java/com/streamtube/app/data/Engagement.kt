package com.streamtube.app.data

import com.streamtube.app.AppContainer
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.data.prefs.K
import com.streamtube.app.ui.describe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

enum class Rating { None, Liked, Disliked }

/**
 * Likes, dislikes and subscriptions: kept in the local library, and sent to YouTube as well when
 * an account is signed in. Returns a message when YouTube refused the change.
 */
class Engagement(private val c: AppContainer) {
    fun rating(videoId: String): Flow<Rating> =
        combine(c.library.inPlaylist(com.streamtube.app.data.db.AppDatabase.LIKED, videoId), c.settings.settings.map { videoId in it.dislikedVideos }.distinctUntilChanged()) { l, d ->
            when { l -> Rating.Liked; d -> Rating.Disliked; else -> Rating.None }
        }

    suspend fun rate(video: VideoItem, to: Rating): String? {
        c.library.setLiked(video, to == Rating.Liked)
        val disliked = c.settings.current.dislikedVideos
        val next = if (to == Rating.Disliked) disliked + video.id else disliked - video.id
        if (next != disliked) c.settings.set(K.dislikedVideos, next)
        if (!c.account.signedIn) return null
        val kind = when (to) { Rating.Liked -> "like"; Rating.Disliked -> "dislike"; Rating.None -> "removelike" }
        return try { c.account.rate(video.id, kind); null } catch (e: Exception) { "Saved here, but YouTube didn't update: ${describe(e)}" }
    }

    suspend fun subscribe(channelUrl: String, name: String, avatar: String?, on: Boolean): String? {
        if (on) c.library.subscribe(channelUrl, name, avatar) else c.library.unsubscribe(channelUrl)
        val id = channelUrl.substringAfter("/channel/", "").substringBefore('/').substringBefore('?')
        if (!c.account.signedIn || !id.startsWith("UC")) return null
        return try { c.account.setSubscribed(id, on); null } catch (e: Exception) { "Saved here, but YouTube didn't update: ${describe(e)}" }
    }
}

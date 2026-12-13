package com.streamtube.app.data

import com.streamtube.app.data.db.AppDatabase
import com.streamtube.app.data.db.FeedVideo
import com.streamtube.app.data.model.ContentItem
import com.streamtube.app.data.model.VideoItem
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Builds the subscription feed locally from each channel's RSS feed ([PersonalFeed] builds Home).
 */
class FeedRepository(
    private val db: AppDatabase,
    private val yt: YouTubeRepository,
) {
    val feed: Flow<List<VideoItem>> = combine(db.feed().feed(), db.subscriptions().all()) { feed, subs ->
        val avatars = subs.associate { it.channelUrl to it.avatar }
        feed.map { it.toVideo(avatars[it.channelUrl]) }
    }

    /** When the feed was last refreshed in this process, so tabs don't refetch on every visit. */
    @Volatile var lastRefresh = 0L

    /** Refreshes every subscribed channel, [parallel] at a time. Returns the number that failed. */
    suspend fun refresh(onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): Int = coroutineScope {
        val subs = db.subscriptions().list()
        val gate = Semaphore(8)
        val done = AtomicInteger()
        val failed = AtomicInteger()
        onProgress(0, subs.size)
        subs.map { sub ->
            async {
                gate.withPermit {
                    runCatching { yt.channelFeed(sub.channelUrl) }
                        .onSuccess { items ->
                            db.feed().upsert(items.map {
                                FeedVideo(it.id, sub.channelUrl, sub.name, it.title, it.thumbnail, it.durationSec,
                                    it.viewCount, it.uploadedAt ?: 0L, it.isShort)
                            })
                        }
                        .onFailure { failed.incrementAndGet() }
                    onProgress(done.incrementAndGet(), subs.size)
                }
            }
        }.awaitAll()
        db.feed().pruneOlderThan(System.currentTimeMillis() - 120L * 86_400_000)
        lastRefresh = System.currentTimeMillis()
        failed.get()
    }

    companion object {
        fun hasPersonalData(historyCount: Int, subsCount: Int) = historyCount > 0 || subsCount > 0
    }
}


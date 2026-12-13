package com.streamtube.app.data

import com.streamtube.app.data.account.AccountRepository
import com.streamtube.app.data.db.AppDatabase
import com.streamtube.app.data.innertube.YouTubeWeb
import com.streamtube.app.data.model.ContentItem
import com.streamtube.app.data.model.VideoItem
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.random.Random

/**
 * Home's "All" feed, built like YouTube's: videos related to what was watched most recently
 * (in this app or, once synced, on the account), to recent searches and new uploads from
 * subscriptions, mixed with the account's own recommendations when signed in.
 *
 * Each [first] call starts over with a fresh pick, so pulling to refresh shows new videos;
 * [next] keeps going for as long as there is something related to show.
 */
class PersonalFeed(
    private val db: AppDatabase,
    private val account: AccountRepository,
    private val related: suspend (String) -> List<ContentItem> = { YouTubeWeb.related(it) },
    private val search: suspend (String) -> List<ContentItem>,
    private val random: Random = Random.Default,
) {
    private val seeds = ArrayDeque<String>()
    private val searches = ArrayDeque<String>()
    private val shown = HashSet<String>()
    private val explored = HashSet<String>()
    private var watched: Set<String> = emptySet()
    private var accountToken: String? = null
    private var accountDone = true
    private var personalPool = ArrayList<String>()

    /** The latest watched video when the feed was built: once it changes, the feed is out of date. */
    var builtFrom: String? = null
        private set

    val hasMore: Boolean get() = seeds.isNotEmpty() || searches.isNotEmpty() || !accountDone || personalPool.any { it !in explored }

    /** Starts over: the latest watches lead, then a varied pick of older ones. */
    suspend fun first(): List<ContentItem> {
        seeds.clear(); searches.clear(); shown.clear(); explored.clear(); personalPool.clear()
        val history = db.history().recent(60)
        watched = history.map { it.videoId }.toHashSet()
        builtFrom = history.firstOrNull()?.videoId
        val longs = history.filter { !it.isShort }.map { it.videoId }
        val ordered = longs.ifEmpty { history.map { it.videoId } }
        val latest = ordered.take(3)
        val older = ordered.drop(3).take(30).shuffled(random)
        seeds += latest
        seeds += older
        searches += db.misc().recentSearches(8).map { it.query }.let { q -> q.take(2) + q.drop(2).shuffled(random) }
        accountToken = null
        accountDone = !account.signedIn
        return page(first = true)
    }

    suspend fun next(): List<ContentItem> = page(first = false)

    /** Videos shown from elsewhere (the popular mix of a new install) that later pages may follow on from. */
    fun addShown(items: List<ContentItem>) {
        items.filterIsInstance<VideoItem>().forEach { if (shown.add(it.id) && !it.isShort) personalPool += it.id }
    }

    private suspend fun page(first: Boolean): List<ContentItem> = coroutineScope {
        // Once the history and searches are used up, keep going from videos this feed showed.
        if (seeds.isEmpty() && searches.isEmpty()) {
            seeds += personalPool.filter { it !in explored }.shuffled(random).take(4)
        }
        val seedIds = List(minOf(if (first) 5 else 4, seeds.size)) { seeds.removeFirst() }
        explored += seedIds
        val queries = List(minOf(if (first) 2 else 1, searches.size)) { searches.removeFirst() }

        val accountJob = async {
            if (accountDone) emptyList()
            else runCatching { account.homeFeed(accountToken) }.getOrNull().let { p ->
                accountToken = p?.continuation
                if (p == null || p.continuation == null) accountDone = true
                p?.items.orEmpty()
            }
        }
        val relatedJobs = seedIds.map { id -> async { runCatching { related(id) }.getOrDefault(emptyList()) } }
        val searchJobs = queries.map { q -> async { runCatching { search(q) }.getOrDefault(emptyList()) } }
        val fresh = if (first) {
            val cutoff = System.currentTimeMillis() - 14L * 86_400_000
            val avatars = db.subscriptions().list().associate { it.channelUrl to it.avatar }
            db.feed().latest(80).filter { it.uploadedAt > cutoff }.map { it.toVideo(avatars[it.channelUrl]) }
                .shuffled(random).take(12)
        } else emptyList()

        // Each source gives its best few; the newest watch's related videos lead.
        val pools = (relatedJobs.awaitAll() + searchJobs.awaitAll()).map { list ->
            val vids = list.filterIsInstance<VideoItem>().filter { usable(it) }
            (vids.take(4) + vids.drop(4).take(10).shuffled(random).take(4)).toMutableList()
        }.toMutableList()
        if (fresh.isNotEmpty()) pools.add(minOf(1, pools.size), fresh.filter { usable(it) }.toMutableList())
        val personal = roundRobin(pools)
        personal.filter { !it.isShort }.forEach { personalPool += it.id }

        val fromAccount = accountJob.await().filterIsInstance<VideoItem>().filter { usable(it) }
        val merged = LinkedHashMap<String, VideoItem>()
        val a = fromAccount.iterator()
        val p = personal.iterator()
        // Two of the user's own picks, then one recommendation from the account, and so on.
        while (a.hasNext() || p.hasNext()) {
            repeat(2) { if (p.hasNext()) p.next().let { merged.putIfAbsent(it.id, it) } }
            if (a.hasNext()) a.next().let { merged.putIfAbsent(it.id, it) }
        }
        shown += merged.keys
        merged.values.toList()
    }

    private fun usable(v: VideoItem) = v.id !in watched && v.id !in shown && !v.isUpcoming

    private fun roundRobin(pools: List<MutableList<VideoItem>>): List<VideoItem> {
        val out = LinkedHashMap<String, VideoItem>()
        var progressed = true
        while (progressed) {
            progressed = false
            for (pool in pools) if (pool.isNotEmpty()) {
                val v = pool.removeAt(0)
                out.putIfAbsent(v.id, v)
                progressed = true
            }
        }
        return out.values.toList()
    }
}

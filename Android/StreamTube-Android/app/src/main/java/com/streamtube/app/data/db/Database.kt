package com.streamtube.app.data.db

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteDatabase
import com.streamtube.app.data.model.VideoItem
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "history", indices = [Index("watchedAt")])
data class HistoryEntry(
    @PrimaryKey val videoId: String,
    val title: String,
    val channelName: String,
    val channelUrl: String,
    val thumbnail: String,
    val durationSec: Long,
    val watchedAt: Long,
    val positionMs: Long = 0,
    val watchCount: Int = 1,
    val isShort: Boolean = false,
) {
    fun toVideo() = VideoItem(id = videoId, title = title, channelName = channelName, channelUrl = channelUrl,
        thumbnail = thumbnail, durationSec = durationSec, uploadedAt = null, isShort = isShort)
}

@Entity(tableName = "subscriptions")
data class Subscription(
    @PrimaryKey val channelUrl: String,
    val channelId: String,
    val name: String,
    val avatar: String?,
    val subscribedAt: Long = System.currentTimeMillis(),
    val lastRefreshed: Long = 0,
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val system: Int = 0,
)

@Entity(tableName = "playlist_videos", primaryKeys = ["playlistId", "videoId"], indices = [Index("playlistId")])
data class PlaylistVideo(
    val playlistId: Long,
    val videoId: String,
    val position: Int,
    val addedAt: Long = System.currentTimeMillis(),
    val title: String,
    val channelName: String,
    val channelUrl: String,
    val thumbnail: String,
    val durationSec: Long,
) {
    fun toVideo() = VideoItem(id = videoId, title = title, channelName = channelName, channelUrl = channelUrl,
        thumbnail = thumbnail, durationSec = durationSec)
}

data class PlaylistSummary(
    val id: Long,
    val name: String,
    val system: Int,
    val updatedAt: Long,
    val count: Int,
    val thumbnail: String?,
)

@Entity(tableName = "saved_playlists")
data class SavedPlaylist(
    @PrimaryKey val url: String,
    val name: String,
    val thumbnail: String?,
    val uploader: String,
    val count: Long,
    val savedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "search_history")
data class SearchQuery(@PrimaryKey val query: String, val at: Long = System.currentTimeMillis())

@Entity(tableName = "blocked_channels")
data class BlockedChannel(@PrimaryKey val url: String, val name: String)

@Entity(tableName = "feed", indices = [Index("uploadedAt"), Index("channelUrl")])
data class FeedVideo(
    @PrimaryKey val videoId: String,
    val channelUrl: String,
    val channelName: String,
    val title: String,
    val thumbnail: String,
    val durationSec: Long,
    val viewCount: Long,
    val uploadedAt: Long,
    val isShort: Boolean,
) {
    fun toVideo(avatar: String?) = VideoItem(id = videoId, title = title, channelName = channelName, channelUrl = channelUrl,
        channelAvatar = avatar, thumbnail = thumbnail, durationSec = durationSec, viewCount = viewCount,
        uploadedAt = uploadedAt, isShort = isShort)
}

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val videoId: String,
    val title: String,
    val channelName: String,
    val thumbnail: String,
    val durationSec: Long,
    val audioOnly: Boolean,
    val qualityLabel: String,
    val status: String,
    val progress: Float = 0f,
    val totalBytes: Long = 0,
    val filePath: String? = null,
    val contentUri: String? = null,
    val mimeType: String? = null,
    val error: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
) {
    companion object {
        const val QUEUED = "queued"
        const val RUNNING = "running"
        const val MERGING = "merging"
        const val DONE = "done"
        const val FAILED = "failed"
    }
}

@Dao
interface HistoryDao {
    @Query("SELECT * FROM history ORDER BY watchedAt DESC")
    fun all(): Flow<List<HistoryEntry>>

    @Query("SELECT * FROM history ORDER BY watchedAt DESC LIMIT :n")
    suspend fun recent(n: Int): List<HistoryEntry>

    @Query("SELECT * FROM history WHERE videoId = :id")
    suspend fun get(id: String): HistoryEntry?

    @Query("SELECT videoId, positionMs, durationSec FROM history")
    fun progress(): Flow<List<ProgressRow>>

    @Upsert suspend fun upsert(e: HistoryEntry)

    @Query("UPDATE history SET positionMs = :pos WHERE videoId = :id")
    suspend fun setPosition(id: String, pos: Long)

    @Query("DELETE FROM history WHERE videoId = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM history")
    suspend fun clear()
}

data class ProgressRow(val videoId: String, val positionMs: Long, val durationSec: Long)

@Dao
interface SubscriptionDao {
    @Query("SELECT * FROM subscriptions ORDER BY name COLLATE NOCASE")
    fun all(): Flow<List<Subscription>>

    @Query("SELECT * FROM subscriptions")
    suspend fun list(): List<Subscription>

    @Query("SELECT EXISTS(SELECT 1 FROM subscriptions WHERE channelUrl = :url)")
    fun isSubscribed(url: String): Flow<Boolean>

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAll(s: List<Subscription>): List<Long>
    @Upsert suspend fun upsert(s: Subscription)

    @Query("UPDATE subscriptions SET avatar = :avatar WHERE channelUrl = :url AND (avatar IS NULL OR avatar != :avatar)")
    suspend fun setAvatar(url: String, avatar: String)

    @Query("DELETE FROM subscriptions WHERE channelUrl = :url")
    suspend fun delete(url: String)
}

@Dao
interface PlaylistDao {
    @Query(
        """SELECT p.id, p.name, p.system, p.updatedAt,
           (SELECT COUNT(*) FROM playlist_videos v WHERE v.playlistId = p.id) AS count,
           (SELECT v.thumbnail FROM playlist_videos v WHERE v.playlistId = p.id ORDER BY v.position LIMIT 1) AS thumbnail
           FROM playlists p ORDER BY p.system DESC, p.updatedAt DESC"""
    )
    fun summaries(): Flow<List<PlaylistSummary>>

    @Query("SELECT * FROM playlists WHERE id = :id")
    fun playlist(id: Long): Flow<PlaylistEntity?>

    @Query("SELECT * FROM playlists WHERE system = 0 ORDER BY updatedAt DESC")
    suspend fun userPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlists ORDER BY id")
    suspend fun allPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlist_videos WHERE playlistId = :id ORDER BY position")
    fun videos(id: Long): Flow<List<PlaylistVideo>>

    @Query("SELECT * FROM playlist_videos WHERE playlistId = :id ORDER BY position")
    suspend fun videosList(id: Long): List<PlaylistVideo>

    @Query("SELECT EXISTS(SELECT 1 FROM playlist_videos WHERE playlistId = :pid AND videoId = :vid)")
    fun contains(pid: Long, vid: String): Flow<Boolean>

    @Query("SELECT playlistId FROM playlist_videos WHERE videoId = :vid")
    suspend fun playlistsContaining(vid: String): List<Long>

    @Insert suspend fun insert(p: PlaylistEntity): Long

    @Query("UPDATE playlists SET name = :name, updatedAt = :now WHERE id = :id")
    suspend fun rename(id: Long, name: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE playlists SET updatedAt = :now WHERE id = :id")
    suspend fun touch(id: Long, now: Long = System.currentTimeMillis())

    @Query("DELETE FROM playlists WHERE id = :id AND system = 0")
    suspend fun delete(id: Long)

    @Query("DELETE FROM playlist_videos WHERE playlistId = :id")
    suspend fun clearVideos(id: Long)

    @Query("SELECT COALESCE(MAX(position), -1) FROM playlist_videos WHERE playlistId = :id")
    suspend fun maxPosition(id: Long): Int

    @Upsert suspend fun upsertVideo(v: PlaylistVideo)
    @Upsert suspend fun upsertVideos(v: List<PlaylistVideo>)

    @Query("DELETE FROM playlist_videos WHERE playlistId = :pid AND videoId = :vid")
    suspend fun removeVideo(pid: Long, vid: String)

    @Transaction
    suspend fun add(pid: Long, v: VideoItem) {
        if (videosList(pid).any { it.videoId == v.id }) return
        upsertVideo(PlaylistVideo(pid, v.id, maxPosition(pid) + 1, title = v.title, channelName = v.channelName,
            channelUrl = v.channelUrl, thumbnail = v.thumbnail, durationSec = v.durationSec))
        touch(pid)
    }

    @Transaction
    suspend fun reorder(pid: Long, orderedIds: List<String>) {
        val current = videosList(pid).associateBy { it.videoId }
        upsertVideos(orderedIds.mapIndexedNotNull { i, id -> current[id]?.copy(position = i) })
        touch(pid)
    }

    @Query("SELECT * FROM saved_playlists ORDER BY savedAt DESC")
    fun saved(): Flow<List<SavedPlaylist>>

    @Query("SELECT EXISTS(SELECT 1 FROM saved_playlists WHERE url = :url)")
    fun isSaved(url: String): Flow<Boolean>

    @Upsert suspend fun save(p: SavedPlaylist)

    @Query("DELETE FROM saved_playlists WHERE url = :url")
    suspend fun unsave(url: String)
}

@Dao
interface MiscDao {
    @Query("SELECT * FROM search_history ORDER BY at DESC LIMIT 50")
    fun searches(): Flow<List<SearchQuery>>

    @Query("SELECT * FROM search_history ORDER BY at DESC LIMIT :n")
    suspend fun recentSearches(n: Int): List<SearchQuery>

    @Upsert suspend fun addSearch(q: SearchQuery)

    @Query("DELETE FROM search_history WHERE `query` = :q")
    suspend fun deleteSearch(q: String)

    @Query("DELETE FROM search_history")
    suspend fun clearSearches()

    @Query("SELECT * FROM blocked_channels ORDER BY name COLLATE NOCASE")
    fun blocked(): Flow<List<BlockedChannel>>

    @Upsert suspend fun block(c: BlockedChannel)

    @Query("DELETE FROM blocked_channels WHERE url = :url")
    suspend fun unblock(url: String)
}

@Dao
interface FeedDao {
    @Query("SELECT * FROM feed ORDER BY uploadedAt DESC LIMIT 600")
    fun feed(): Flow<List<FeedVideo>>

    @Query("SELECT * FROM feed ORDER BY uploadedAt DESC LIMIT :n")
    suspend fun latest(n: Int): List<FeedVideo>

    @Upsert suspend fun upsert(v: List<FeedVideo>)

    @Query("DELETE FROM feed WHERE channelUrl NOT IN (SELECT channelUrl FROM subscriptions)")
    suspend fun pruneUnsubscribed()

    @Query("DELETE FROM feed WHERE uploadedAt < :before")
    suspend fun pruneOlderThan(before: Long)
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun all(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun get(id: Long): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE videoId = :vid AND status = 'done' LIMIT 1")
    suspend fun completedFor(vid: String): DownloadEntity?

    @Insert suspend fun insert(d: DownloadEntity): Long

    @Upsert suspend fun update(d: DownloadEntity)

    @Query("UPDATE downloads SET progress = :p, status = :status, totalBytes = :total WHERE id = :id")
    suspend fun progress(id: Long, p: Float, status: String, total: Long)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun delete(id: Long)
}

@Database(
    entities = [HistoryEntry::class, Subscription::class, PlaylistEntity::class, PlaylistVideo::class,
        SavedPlaylist::class, SearchQuery::class, BlockedChannel::class, FeedVideo::class, DownloadEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun history(): HistoryDao
    abstract fun subscriptions(): SubscriptionDao
    abstract fun playlists(): PlaylistDao
    abstract fun misc(): MiscDao
    abstract fun feed(): FeedDao
    abstract fun downloads(): DownloadDao

    companion object {
        const val WATCH_LATER = 1L
        const val LIKED = 2L
        const val SYSTEM_WATCH_LATER = 2
        const val SYSTEM_LIKED = 1

        private val seed = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                val now = System.currentTimeMillis()
                db.execSQL("INSERT INTO playlists (id, name, createdAt, updatedAt, system) VALUES ($WATCH_LATER, 'Watch later', $now, $now, $SYSTEM_WATCH_LATER)")
                db.execSQL("INSERT INTO playlists (id, name, createdAt, updatedAt, system) VALUES ($LIKED, 'Liked videos', $now, $now, $SYSTEM_LIKED)")
            }
        }

        fun build(context: Context, inMemory: Boolean = false): AppDatabase {
            val b = if (inMemory) Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            else Room.databaseBuilder(context, AppDatabase::class.java, "streamtube.db")
            return b.addCallback(seed).build()
        }
    }
}

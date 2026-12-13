package com.streamtube.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.streamtube.app.data.model.ChannelItem
import com.streamtube.app.data.model.ContentItem
import com.streamtube.app.data.model.PlaylistItem
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.data.services.Branding
import com.streamtube.app.ui.LocalActions
import com.streamtube.app.ui.LocalContainer
import com.streamtube.app.ui.LocalSettings
import com.streamtube.app.ui.theme.StreamTubeTheme
import com.streamtube.app.util.Format
import kotlinx.coroutines.launch

/** DeArrow's community title and thumbnail for [video], when turned on in Settings. */
@Composable
fun rememberBranding(video: VideoItem): Branding {
    val s = LocalSettings.current
    val c = LocalContainer.current
    if (!s.daTitles && !s.daThumbnails) return Branding(null, null)
    val initial = remember(video.id) { c.deArrow.cached(video.id) ?: Branding(null, null) }
    val b by produceState(initial, video.id) {
        value = runCatching { c.deArrow.branding(s.daServer, s.daThumbServer, video.id) }.getOrDefault(Branding(null, null))
    }
    return Branding(b.title.takeIf { s.daTitles }, b.thumbnail.takeIf { s.daThumbnails })
}

@Composable
fun thumbnailShape(): Shape = if (LocalSettings.current.roundedThumbnails) RoundedCornerShape(12.dp) else RectangleShape

@Composable
fun VideoThumbnail(
    video: VideoItem,
    modifier: Modifier = Modifier,
    shape: Shape = thumbnailShape(),
    thumbnailOverride: String? = null,
    progress: Float = 0f,
    showBadges: Boolean = true,
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    val extra = StreamTubeTheme.extra
    Box(modifier.aspectRatio(16f / 9f).clip(shape).background(extra.skeleton)) {
        AsyncImage(
            model = thumbnailOverride ?: video.thumbnail,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (showBadges) {
            val badge = when {
                video.isLive -> "LIVE"
                video.isUpcoming -> "UPCOMING"
                video.durationSec > 0 -> Format.duration(video.durationSec)
                video.isShort -> "SHORTS"
                else -> null
            }
            if (badge != null) {
                Row(
                    Modifier.align(Alignment.BottomEnd).padding(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (video.isLive) extra.live else extra.badge)
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (video.isLive) {
                        Icon(Icons.Filled.Sensors, null, Modifier.size(12.dp), tint = Color.White)
                        Spacer(Modifier.width(3.dp))
                    }
                    Text(badge, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp)
                }
            }
        }
        if (progress > 0.01f) {
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.35f)))
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(progress.coerceIn(0f, 1f)).height(3.dp).background(MaterialTheme.colorScheme.primary))
        }
        overlay()
    }
}

private fun metaLine(v: VideoItem, hideViews: Boolean, includeChannel: Boolean): String {
    val views = if (hideViews) null else if (v.isLive) Format.watching(v.viewCount) else Format.views(v.viewCount)
    val time = if (v.isLive) null else v.uploadedAt?.let { Format.relative(it) } ?: v.uploadedText
    return Format.meta(if (includeChannel) v.channelName else null, views, time)
}

/** Full-width YouTube-style card: thumbnail, avatar, title and meta line. */
@Composable
fun VideoCard(
    video: VideoItem,
    modifier: Modifier = Modifier,
    progress: Float = 0f,
    queue: List<VideoItem>? = null,
    edgeToEdge: Boolean = false,
) {
    val actions = LocalActions.current
    val c = LocalContainer.current
    val s = LocalSettings.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val branding = rememberBranding(video)
    val rounded = s.roundedThumbnails && !edgeToEdge
    Column(
        modifier.fillMaxWidth().combinedClickable(
            onClick = { if (video.isShort && !s.shortsInRegularPlayer) actions.openShort(video) else actions.playVideo(video, queue) },
            onLongClick = { actions.showVideoMenu(video) },
        ).padding(bottom = 20.dp)
    ) {
        VideoThumbnail(
            video,
            Modifier.padding(horizontal = if (rounded) 12.dp else 0.dp),
            shape = if (rounded) RoundedCornerShape(12.dp) else RectangleShape,
            thumbnailOverride = branding.thumbnail,
            progress = progress,
        )
        Row(Modifier.padding(start = 6.dp, top = 6.dp)) {
            if (!s.hideChannelAvatars) {
                val openChannel: () -> Unit = when {
                    video.channelUrl.isNotBlank() -> ({ actions.openChannel(video.channelUrl, video.channelName) })
                    else -> ({
                        scope.launch {
                            val url = runCatching { c.youtube.video(video.id).channelUrl }.getOrNull()
                            if (!url.isNullOrBlank()) actions.openChannel(url, video.channelName)
                            else actions.toast("Couldn't open the channel")
                        }
                    })
                }
                Box(
                    Modifier.size(48.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .clickable(onClick = openChannel),
                    contentAlignment = Alignment.Center,
                ) {
                    // Some feeds send no avatar for a few channels: look it up instead of leaving a blank circle.
                    val avatar by androidx.compose.runtime.produceState(video.channelAvatar ?: c.youtube.knownAvatar(video.channelUrl), video.channelUrl) {
                        if (value == null) value = c.youtube.channelAvatar(video.channelUrl)
                    }
                    Avatar(avatar, 36.dp)
                }
                Spacer(Modifier.width(6.dp))
            } else {
                Spacer(Modifier.width(6.dp))
            }
            Column(Modifier.weight(1f).padding(top = 7.dp)) {
                Text(
                    branding.title ?: video.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, lineHeight = 21.sp),
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        metaLine(video, s.hideViewCounts, includeChannel = true),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = { actions.showVideoMenu(video) }, modifier = Modifier.offset(y = (-8).dp)) {
                Icon(Icons.Filled.MoreVert, "More", Modifier.size(20.dp))
            }
        }
    }
}

/** Compact row: small thumbnail on the left. Used in search, history, playlists, related. */
@Composable
fun VideoRow(
    video: VideoItem,
    modifier: Modifier = Modifier,
    progress: Float = 0f,
    queue: List<VideoItem>? = null,
    queueTitle: String? = null,
    playlistId: Long? = null,
    fromHistory: Boolean = false,
    highlighted: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val actions = LocalActions.current
    val s = LocalSettings.current
    val branding = rememberBranding(video)
    Row(
        modifier.fillMaxWidth()
            .background(if (highlighted) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent)
            .combinedClickable(
                onClick = onClick ?: { if (video.isShort && !s.shortsInRegularPlayer && queue == null) actions.openShort(video) else actions.playVideo(video, queue, queueTitle) },
                onLongClick = { actions.showVideoMenu(video, playlistId, fromHistory) },
            )
            .padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (leading != null) { Box(Modifier.align(Alignment.CenterVertically)) { leading() }; Spacer(Modifier.width(4.dp)) }
        VideoThumbnail(
            video, Modifier.width(168.dp),
            shape = RoundedCornerShape(if (s.roundedThumbnails) 8.dp else 0.dp),
            thumbnailOverride = branding.thumbnail, progress = progress,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                branding.title ?: video.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                video.channelName, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val meta = metaLine(video, s.hideViewCounts, includeChannel = false)
            if (meta.isNotBlank()) Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        IconButton(onClick = { actions.showVideoMenu(video, playlistId, fromHistory) }, modifier = Modifier.offset(y = (-6).dp)) {
            Icon(Icons.Filled.MoreVert, "More", Modifier.size(20.dp))
        }
    }
}

/** Vertical Shorts card for shelves and the Shorts tab of a channel. */
@Composable
fun ShortCard(video: VideoItem, list: List<VideoItem>, modifier: Modifier = Modifier) {
    val actions = LocalActions.current
    val s = LocalSettings.current
    val branding = rememberBranding(video)
    Box(
        modifier.aspectRatio(9f / 16f).clip(RoundedCornerShape(10.dp)).background(StreamTubeTheme.extra.skeleton)
            .combinedClickable(
                onClick = { if (s.shortsInRegularPlayer) actions.playVideo(video) else actions.openShort(video, list) },
                onLongClick = { actions.showVideoMenu(video) },
            )
    ) {
        AsyncImage(
            model = branding.thumbnail ?: "https://i.ytimg.com/vi/${video.id}/oar2.jpg",
            contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f))))
        Column(Modifier.align(Alignment.BottomStart).padding(10.dp)) {
            Text(branding.title ?: video.title, color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!s.hideViewCounts && video.viewCount >= 0) {
                Text(Format.views(video.viewCount), color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
fun ChannelRow(channel: ChannelItem, modifier: Modifier = Modifier, subscribed: Boolean? = null, onToggleSubscribe: (() -> Unit)? = null) {
    val actions = LocalActions.current
    val s = LocalSettings.current
    Row(
        modifier.fillMaxWidth().combinedClickable(onClick = { actions.openChannel(channel.url, channel.name) })
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(136.dp), contentAlignment = Alignment.Center) { Avatar(channel.avatar, 88.dp) }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(channel.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                if (channel.verified) VerifiedBadge()
            }
            val meta = Format.meta(
                if (s.hideSubscriberCounts) null else Format.subscribers(channel.subscribers),
                channel.videoCount.takeIf { it > 0 }?.let { "$it videos" },
            )
            if (meta.isNotBlank()) Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (subscribed != null && onToggleSubscribe != null) {
                Spacer(Modifier.height(8.dp))
                SubscribeButton(subscribed, onToggleSubscribe, compact = true)
            }
        }
    }
}

@Composable
fun VerifiedBadge() {
    Spacer(Modifier.width(4.dp))
    Icon(Icons.Filled.CheckCircle, "Verified", Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun PlaylistRow(playlist: PlaylistItem, modifier: Modifier = Modifier) {
    val actions = LocalActions.current
    Row(
        modifier.fillMaxWidth().combinedClickable(onClick = { actions.openPlaylist(playlist.url) }).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        PlaylistThumb(playlist.thumbnail, playlist.count, Modifier.width(168.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(playlist.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(
                Format.meta(playlist.uploader.ifBlank { null }, if (playlist.isMix) "Mix" else "Playlist"),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            )
        }
    }
}

/** A playlist thumbnail with YouTube's stacked look and a video-count badge. */
@Composable
fun PlaylistThumb(url: String?, count: Long, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(8.dp)) {
    val extra = StreamTubeTheme.extra
    Column(modifier) {
        Box(Modifier.padding(horizontal = 10.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f)))
        Spacer(Modifier.height(2.dp))
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(shape).background(extra.skeleton)) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Row(
                Modifier.align(Alignment.BottomEnd).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(extra.badge).padding(horizontal = 4.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null, Modifier.size(14.dp), tint = Color.White)
                if (count >= 0) { Spacer(Modifier.width(2.dp)); Text("$count", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium) }
            }
        }
    }
}

@Composable
fun SubscribeButton(subscribed: Boolean, onClick: () -> Unit, compact: Boolean = false) {
    val extra = StreamTubeTheme.extra
    val bg by androidx.compose.animation.animateColorAsState(if (subscribed) extra.chip else extra.subscribe, label = "subBg")
    val fg by androidx.compose.animation.animateColorAsState(if (subscribed) MaterialTheme.colorScheme.onSurface else extra.onSubscribe, label = "subFg")
    androidx.compose.material3.Surface(onClick = onClick, shape = RoundedCornerShape(18.dp), color = bg, contentColor = fg) {
        androidx.compose.animation.AnimatedContent(subscribed, label = "sub") { sub ->
            Text(
                if (sub) "Subscribed" else "Subscribe",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = if (compact) 14.dp else 16.dp, vertical = if (compact) 6.dp else 8.dp),
            )
        }
    }
}

/** Renders any search/channel/related result with the matching row style. */
@Composable
fun ContentItemRow(item: ContentItem, progress: Map<String, Float>, videos: List<VideoItem>? = null) {
    when (item) {
        is VideoItem -> VideoRow(item, progress = progress[item.id] ?: 0f)
        is ChannelItem -> ChannelRow(item)
        is PlaylistItem -> PlaylistRow(item)
    }
}

// --------------------------------------------------------------- skeletons

@Composable
fun VideoCardSkeleton(rounded: Boolean = LocalSettings.current.roundedThumbnails) {
    Column(Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
        Box(Modifier.padding(horizontal = if (rounded) 12.dp else 0.dp).fillMaxWidth().aspectRatio(16f / 9f).shimmer(if (rounded) RoundedCornerShape(12.dp) else RectangleShape))
        Row(Modifier.padding(12.dp)) {
            Box(Modifier.size(36.dp).shimmer(RoundedCornerShape(50)))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Box(Modifier.fillMaxWidth(0.92f).height(14.dp).shimmer())
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth(0.6f).height(12.dp).shimmer())
            }
        }
    }
}

@Composable
fun VideoRowSkeleton() {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Box(Modifier.width(168.dp).aspectRatio(16f / 9f).shimmer())
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(top = 2.dp)) {
            Box(Modifier.fillMaxWidth().height(13.dp).shimmer())
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth(0.7f).height(13.dp).shimmer())
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth(0.5f).height(11.dp).shimmer())
        }
    }
}

@Composable
fun ShortsShelfHeader(modifier: Modifier = Modifier) {
    Row(modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(com.streamtube.app.ui.icons.AppIcons.Shorts, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(8.dp))
        Text("Shorts", style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(StreamTubeTheme.extra.divider))
}

@Composable
fun ThickDivider() {
    Box(Modifier.fillMaxWidth().height(6.dp).background(StreamTubeTheme.extra.chip))
}


@Composable
fun OutlinedPill(text: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, shape = RoundedCornerShape(18.dp)) { Text(text) }
}

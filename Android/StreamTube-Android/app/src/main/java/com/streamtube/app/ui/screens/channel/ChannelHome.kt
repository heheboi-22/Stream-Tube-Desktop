package com.streamtube.app.ui.screens.channel

import androidx.compose.ui.platform.LocalResources
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.ViewCarousel
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.streamtube.app.data.innertube.ChannelHome
import com.streamtube.app.data.model.ChannelDetails
import com.streamtube.app.data.model.ChannelItem
import com.streamtube.app.data.model.PlaylistItem
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.ui.LocalActions
import com.streamtube.app.ui.LocalSettings
import com.streamtube.app.ui.components.Avatar
import com.streamtube.app.ui.components.ErrorState
import com.streamtube.app.ui.components.PlaylistThumb
import com.streamtube.app.ui.components.ShortCard
import com.streamtube.app.ui.components.StateMessage
import com.streamtube.app.ui.components.VideoCard
import com.streamtube.app.ui.components.VideoCardSkeleton
import com.streamtube.app.ui.components.VideoRow
import com.streamtube.app.ui.components.VideoThumbnail
import com.streamtube.app.ui.components.rememberBranding
import com.streamtube.app.ui.components.shimmer
import com.streamtube.app.util.Format

/** A channel's Home tab, as the channel arranged it: the featured video, then its shelves. */
@Composable
internal fun HomeTab(vm: ChannelViewModel, d: ChannelDetails) {
    LaunchedEffect(d.id) { vm.loadHome(d.id) }
    val state by vm.home.collectAsState()
    val progress by vm.progress.collectAsState()
    val settings = LocalSettings.current
    // Personal touch: each channel's Home can be browsed as carousels (like YouTube) or as one list.
    var asList by rememberSaveable(d.id) { mutableStateOf(false) }
    val home = state.home
    when {
        home == null && state.error != null -> ErrorState(state.error!!, onRetry = { vm.loadHome(d.id, force = true) })
        home == null -> Column { repeat(3) { VideoCardSkeleton() }; ShelfSkeleton() }
        home.featured == null && home.shelves.isEmpty() -> StateMessage(Icons.Outlined.VideoLibrary, "No Home page", "This channel hasn't arranged a Home page. Its videos are in the Videos tab.")
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            home.featured?.let { f ->
                item(key = "featured") {
                    val v = f.copy(channelAvatar = f.channelAvatar ?: d.avatar, channelName = f.channelName.ifBlank { d.name }, channelUrl = f.channelUrl.ifBlank { d.url })
                    VideoCard(v, progress = progress[v.id] ?: 0f)
                }
            }
            item(key = "layout") {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${home.shelves.size} sections", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    IconButton(onClick = { asList = !asList }) {
                        Icon(if (asList) Icons.Outlined.ViewCarousel else Icons.AutoMirrored.Outlined.ViewList, if (asList) "Show as carousels" else "Show as a list")
                    }
                }
            }
            home.shelves.forEachIndexed { i, shelf ->
                val items = shelf.items.filter { !(settings.hideShorts && it is VideoItem && it.isShort) }
                if (items.isEmpty()) return@forEachIndexed
                item(key = "s$i-title") {
                    Text(
                        shelf.title.ifBlank { if (shelf.shorts) "Shorts" else "Videos" }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                    )
                }
                if (asList && !shelf.shorts) {
                    items(items.take(6), key = { "s$i-" + it.key }) { item -> ShelfListItem(item, d, progress) }
                } else item(key = "s$i") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val shorts = items.filterIsInstance<VideoItem>().map { it.copy(isShort = true) }
                        items(items, key = { it.key }) { item ->
                            when {
                                item is VideoItem && (shelf.shorts || item.isShort) -> ShortCard(item.copy(isShort = true), shorts, Modifier.width(150.dp))
                                item is VideoItem -> ShelfVideo(item, progress[item.id] ?: 0f)
                                item is PlaylistItem -> ShelfPlaylist(item)
                                item is ChannelItem -> ShelfChannel(item)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfListItem(item: com.streamtube.app.data.model.ContentItem, d: ChannelDetails, progress: Map<String, Float>) {
    when (item) {
        is VideoItem -> VideoRow(item.copy(channelName = item.channelName.ifBlank { d.name }), progress = progress[item.id] ?: 0f)
        is PlaylistItem -> com.streamtube.app.ui.components.PlaylistRow(item)
        is ChannelItem -> com.streamtube.app.ui.components.ChannelRow(item)
    }
}

@Composable
private fun ShelfVideo(v: VideoItem, progress: Float) {
    val actions = LocalActions.current
    val settings = LocalSettings.current
    val branding = rememberBranding(v)
    Column(Modifier.width(220.dp).clip(RoundedCornerShape(8.dp)).clickable { actions.playVideo(v) }) {
        VideoThumbnail(v, Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp), thumbnailOverride = branding.thumbnail, progress = progress)
        Spacer(Modifier.height(6.dp))
        Text(branding.title ?: v.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val views = if (settings.hideViewCounts) null else Format.views(LocalResources.current, v.viewCount).takeIf { v.viewCount >= 0 }
        Text(Format.meta(views, Format.uploadTime(LocalResources.current, v.uploadedAt, v.uploadedText)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun ShelfPlaylist(p: PlaylistItem) {
    val actions = LocalActions.current
    Column(Modifier.width(200.dp).clip(RoundedCornerShape(8.dp)).clickable { actions.openPlaylist(p.url) }) {
        PlaylistThumb(p.thumbnail, p.count, Modifier.fillMaxWidth())
        Spacer(Modifier.height(6.dp))
        Text(p.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ShelfChannel(ch: ChannelItem) {
    val actions = LocalActions.current
    Column(Modifier.width(110.dp).clip(RoundedCornerShape(8.dp)).clickable { actions.openChannel(ch.url, ch.name) }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Avatar(ch.avatar, 84.dp)
        Spacer(Modifier.height(6.dp))
        Text(ch.name, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ShelfSkeleton() {
    Column(Modifier.padding(16.dp)) {
        Box(Modifier.width(140.dp).height(16.dp).shimmer())
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            repeat(2) { Box(Modifier.width(220.dp).aspectRatio(16f / 9f).shimmer()) }
        }
    }
}

internal data class HomeState(val home: ChannelHome? = null, val error: String? = null)

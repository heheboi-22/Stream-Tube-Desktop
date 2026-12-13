package com.streamtube.app.ui.screens.watch

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.streamtube.app.data.innertube.EndScreenElement
import com.streamtube.app.data.innertube.EndScreenTarget
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.player.PlayerManager
import com.streamtube.app.player.PlayerState
import com.streamtube.app.util.Format

/** The creator's end screen cards, placed over the picture where YouTube places them. */
@Composable
fun EndScreenOverlay(cards: List<EndScreenElement>, positionMs: Long, videoAspect: Float, onOpen: (EndScreenElement) -> Unit, modifier: Modifier = Modifier) {
    val showing = cards.filter { positionMs in it.startMs..it.endMs }
    if (showing.isEmpty()) return
    BoxWithConstraints(modifier.fillMaxSize()) {
        // The picture is fitted inside the player, letterboxed or pillarboxed.
        val a = videoAspect.coerceIn(0.5f, 2.5f)
        val boxAspect = maxWidth / maxHeight
        val vw = if (boxAspect > a) maxHeight * a else maxWidth
        val vh = if (boxAspect > a) maxHeight else maxWidth / a
        val ox = (maxWidth - vw) / 2
        val oy = (maxHeight - vh) / 2
        for (card in showing) {
            val w = vw * card.width
            val channel = card.target is EndScreenTarget.Channel
            Box(
                Modifier.offset(x = ox + vw * card.left, y = oy + vh * card.top).width(w).aspectRatio(card.aspectRatio)
                    .clip(if (channel) CircleShape else RoundedCornerShape(4.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.7f), if (channel) CircleShape else RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.5f))
                    .clickable { onOpen(card) }
                    .semantics { contentDescription = card.title },
            ) {
                AsyncImage(card.image, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                if (card.target is EndScreenTarget.Playlist) {
                    Box(Modifier.align(Alignment.CenterEnd).fillMaxSize(0.38f).background(Color.Black.copy(alpha = 0.7f)), contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null, tint = Color.White)
                    }
                }
            }
        }
    }
}

/** At the end of a video: "Up next in 5", with Cancel and play now, as on YouTube. */
@Composable
fun UpNextOverlay(state: PlayerState, manager: PlayerManager, fullscreen: Boolean, modifier: Modifier = Modifier) {
    val next = state.upNext
    AnimatedVisibility(state.autoplayIn > 0 && next != null, modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
        val v = next ?: return@AnimatedVisibility
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.8f)).clickable(enabled = false) {}, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(12.dp)) {
                Text("Up next in ${state.autoplayIn}", color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp)
                Spacer(Modifier.height(if (fullscreen) 12.dp else 6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { manager.playUpNext() }) {
                    AsyncImage(v.thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.width(if (fullscreen) 200.dp else 120.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.width(if (fullscreen) 260.dp else 170.dp)) {
                        Text(v.title, color = Color.White, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = if (fullscreen) 16.sp else 14.sp)
                        Text(v.channelName, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 1)
                    }
                }
                Spacer(Modifier.height(if (fullscreen) 16.dp else 6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    TextButton(onClick = { manager.cancelAutoplay() }) { Text("Cancel", color = Color.White, fontWeight = FontWeight.SemiBold) }
                    Box(Modifier.size(52.dp).clip(CircleShape).clickable { manager.playUpNext() }, contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            progress = { 1f - (state.autoplayIn - 1) / 5f }, color = Color.White, trackColor = Color.White.copy(alpha = 0.25f),
                            strokeWidth = 3.dp, modifier = Modifier.size(52.dp),
                        )
                        Icon(Icons.Filled.PlayArrow, "Play now", tint = Color.White, modifier = Modifier.size(30.dp))
                    }
                }
            }
        }
    }
}

/** Fullscreen's "More videos": swipe up on the video (or tap More videos) for a row of recommendations. */
@Composable
fun MoreVideosShelf(related: List<VideoItem>, onPlay: (VideoItem) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    var dragged by remember { mutableFloatStateOf(0f) }
    Column(
        modifier.fillMaxWidth()
            .offset(y = (dragged.coerceAtLeast(0f) / 2.75f).dp)
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f), Color.Black.copy(alpha = 0.92f))))
            .draggable(rememberDraggableState { dragged += it }, Orientation.Vertical, onDragStopped = { v -> if (dragged > 120f || v > 1500f) onClose(); dragged = 0f })
            .padding(top = 28.dp, bottom = 16.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("More videos", color = Color.White, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close", tint = Color.White) }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(related, key = { it.id }) { v ->
                Column(Modifier.width(240.dp).clip(RoundedCornerShape(8.dp)).clickable { onPlay(v) }) {
                    Box {
                        AsyncImage(v.thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)))
                        if (v.durationSec > 0) Text(
                            Format.duration(v.durationSec), color = Color.White, fontSize = 11.sp,
                            modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp).background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(3.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(v.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(v.channelName, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}

/** Opens what an end screen card points to. */
fun EndScreenElement.open(manager: PlayerManager, actions: com.streamtube.app.ui.AppActions, leaveFullscreen: () -> Unit) {
    when (val t = target) {
        is EndScreenTarget.Video -> manager.play(VideoItem(t.id, title))
        is EndScreenTarget.Playlist -> { leaveFullscreen(); actions.openPlaylist("https://www.youtube.com/playlist?list=${t.id}") }
        is EndScreenTarget.Channel -> { leaveFullscreen(); actions.openChannel("https://www.youtube.com/channel/${t.id}", title) }
    }
}

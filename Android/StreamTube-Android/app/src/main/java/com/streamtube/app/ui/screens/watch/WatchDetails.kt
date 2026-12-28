package com.streamtube.app.ui.screens.watch

import com.streamtube.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalResources
import kotlinx.coroutines.launch
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.gestures.draggable
import com.streamtube.app.data.Rating
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.border

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.semantics.Role
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.WatchLater
import androidx.compose.material.icons.filled.WatchLater
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.streamtube.app.data.model.Comment
import com.streamtube.app.data.model.VideoDetails
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.player.PlayerManager
import com.streamtube.app.player.PlayerState
import com.streamtube.app.ui.FocusSurface
import com.streamtube.app.ui.LocalActions
import com.streamtube.app.ui.LocalSettings
import com.streamtube.app.ui.components.Avatar
import com.streamtube.app.ui.components.ErrorState
import com.streamtube.app.ui.components.Hairline
import com.streamtube.app.ui.components.OnNearEnd
import com.streamtube.app.ui.components.SubscribeButton
import com.streamtube.app.ui.components.pressable
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.mutableStateOf
import com.streamtube.app.ui.components.VerifiedBadge
import com.streamtube.app.ui.components.VideoCard
import com.streamtube.app.ui.components.VideoRow
import com.streamtube.app.ui.components.VideoCardSkeleton
import com.streamtube.app.ui.components.rememberBranding
import com.streamtube.app.ui.components.rememberRichText
import com.streamtube.app.ui.components.shimmer
import com.streamtube.app.ui.theme.StreamTubeTheme
import com.streamtube.app.util.Format

enum class WatchPanel { Description, Comments, Chapters, Queue, LiveChat }

/** Returns a handler for links in descriptions and comments. */
@Composable
fun rememberLinkHandler(manager: PlayerManager, onSeek: () -> Unit): (String) -> Unit {
    val actions = LocalActions.current
    return remember(manager) {
        { link: String ->
            val cur = manager.state.value.current?.id
            val t = when {
                link.startsWith("t:") -> link.removePrefix("t:").toLongOrNull()
                cur != null && link.contains(cur) && Regex("[?&#]t=").containsMatchIn(link) ->
                    Regex("[?&#]t=(\\d+)").find(link)?.groupValues?.get(1)?.toLongOrNull()
                else -> null
            }
            if (t != null) { manager.seekTo(t * 1000); onSeek() } else if (!actions.handleLink(link)) actions.openUrl(link)
        }
    }
}

@Composable
fun WatchDetails(
    manager: PlayerManager,
    state: PlayerState,
    vm: WatchViewModel,
    onPanel: (WatchPanel) -> Unit,
    onDownload: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings = LocalSettings.current
    val resources = LocalResources.current
    val actions = LocalActions.current
    val d = state.details
    val v = state.current ?: return
    val votes by vm.votes.collectAsState()
    val subscribed by vm.subscribed.collectAsState()
    val rating by vm.rating.collectAsState()
    val progress by manager.progress.collectAsState()
    val cues by vm.callsToAction.collectAsState()
    // Light up like / subscribe while the creator asks for it (and a moment after).
    val cue = remember(cues, progress.positionMs / 500) { cues.firstOrNull { progress.positionMs in it.startMs..(it.endMs + 1500) } }
    LaunchedEffect(vm) { vm.messages.collect { actions.toast(it) } }
    val watchLater by vm.inWatchLater.collectAsState()
    val commentsCtrl by vm.comments.collectAsState()
    val branding = rememberBranding(v)
    val listState = rememberLazyListState()
    val related = remember(d) { d?.related?.filterIsInstance<VideoItem>().orEmpty() }

    LazyColumn(modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "title") {
            Column(Modifier.fillMaxWidth().clickable { if (d != null) onPanel(WatchPanel.Description) }.padding(horizontal = 12.dp, vertical = 12.dp)) {
                Text(
                    branding.title ?: v.title, style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp, lineHeight = 24.sp),
                    fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                val views = if (settings.hideViewCounts) null else if (v.isLive) Format.watching(LocalResources.current, d?.viewCount ?: v.viewCount) else Format.views(LocalResources.current, d?.viewCount ?: v.viewCount)
                val time = Format.uploadTime(LocalResources.current, d?.uploadedAt ?: v.uploadedAt, d?.uploadedText ?: v.uploadedText)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(Format.meta(views, time), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!settings.hideDescription && d != null) {
                        Text(stringResource(R.string.watch_more), modifier = Modifier.padding(start = 4.dp), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        item(key = "channel") {
            Row(
                Modifier.fillMaxWidth().clickable { actions.openChannel(v.channelUrl, v.channelName) }.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(d?.channelAvatar ?: v.channelAvatar, 40.dp)
                Spacer(Modifier.width(12.dp))
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(v.channelName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                    if (d?.channelVerified == true) VerifiedBadge()
                    if (!settings.hideSubscriberCounts && (d?.channelSubscribers ?: -1) >= 0) {
                        Spacer(Modifier.width(8.dp))
                        Text(Format.compact(LocalResources.current, d!!.channelSubscribers), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
                Spacer(Modifier.width(8.dp))
                GlowBox(active = cue?.subscribe == true && !subscribed, shape = RoundedCornerShape(18.dp)) {
                    SubscribeButton(subscribed, { vm.toggleSubscribe() })
                }
            }
        }
        item(key = "actions") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                item {
                    GlowBox(active = cue?.like == true && rating != Rating.Liked, shape = RoundedCornerShape(PillHeight / 2)) {
                        LikePill(
                            likes = d?.likeCount?.takeIf { it >= 0 } ?: votes?.likes ?: -1,
                            dislikes = if (settings.rydEnabled) votes?.dislikes ?: -1 else -1,
                            percentage = settings.rydPercentage,
                            rating = rating,
                            onLike = { vm.toggleLike() },
                            onDislike = { vm.toggleDislike() },
                        )
                    }
                }
                item { ActionPill(Icons.AutoMirrored.Outlined.Reply, stringResource(R.string.watch_share), mirrorIcon = true) { actions.share(v.title, v.url) } }
                if (!v.isLive) item { ActionPill(Icons.Outlined.Download, stringResource(R.string.watch_download), onClick = onDownload) }
                item { ActionPill(Icons.AutoMirrored.Filled.PlaylistAdd, stringResource(R.string.watch_save), onClick = onSave) }
                item {
                    ActionPill(if (watchLater) Icons.Filled.WatchLater else Icons.Outlined.WatchLater, if (watchLater) stringResource(R.string.watch_saved) else stringResource(R.string.watch_watch_later)) {
                        actions.toast(if (!watchLater) resources.getString(R.string.watch_saved_to_watch_later) else resources.getString(R.string.watch_removed_from_watch_later))
                        vm.toggleWatchLater(v)
                    }
                }
                if (!v.isLive) item {
                    ActionPill(Icons.Outlined.Headphones, if (state.audioOnly) stringResource(R.string.watch_audio_only_on) else stringResource(R.string.watch_audio_only), selected = state.audioOnly) { manager.setAudioOnly(!state.audioOnly) }
                }
                if (state.queue.size > 1) item { ActionPill(Icons.AutoMirrored.Outlined.QueueMusic, stringResource(R.string.watch_queue, state.queueIndex + 1, state.queue.size)) { onPanel(WatchPanel.Queue) } }
            }
        }
        if (!settings.hideComments) item(key = "comments") {
            val live = vm.liveChat.collectAsState().value
            if (live != null) LiveChatTeaser(live) { onPanel(WatchPanel.LiveChat) }
            else commentsCtrl?.let { ctrl ->
                val cs by ctrl.state.collectAsState()
                CommentsTeaser(
                    count = cs.countText?.let { t -> t.filter(Char::isDigit).toLongOrNull()?.takeIf { t.none(Char::isLetter) }?.let { Format.compact(LocalResources.current, it) } ?: t } ?: cs.items.size.takeIf { it > 0 }?.let { if (cs.endReached) "$it" else "$it+" },
                    first = cs.items.firstOrNull(), loading = cs.loading,
                    disabled = cs.disabled, onClick = { onPanel(WatchPanel.Comments) },
                )
            }
        }
        val chapters = d?.chapters.orEmpty()
        if (chapters.isNotEmpty() && !settings.hideChapters) item(key = "chapters") {
            Column(Modifier.padding(top = 4.dp, bottom = 8.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.watch_chapters), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { onPanel(WatchPanel.Chapters) }) { Text(stringResource(R.string.watch_view_all)) }
                }
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(chapters) { ch ->
                        Column(Modifier.width(150.dp).clip(RoundedCornerShape(8.dp)).clickable { manager.seekTo(ch.startSec * 1000) }) {
                            AsyncImage(ch.thumbnail ?: d?.thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(StreamTubeTheme.extra.skeleton))
                            Spacer(Modifier.height(4.dp))
                            Text(ch.title, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(Format.position(ch.startSec * 1000), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
            }
        }
        if (!settings.hideRelated) {
            if (d == null && state.error == null) items(3) { VideoCardSkeleton() }
            items(related, key = { "r" + it.id }) { r ->
                // Clicking a recommendation keeps this video as the previous entry, so Previous returns here.
                val queue = remember(state.queue, state.queueIndex, r.id) { state.withRecommended(r).queue }
                VideoCard(r, Modifier.animateItem(), queue = queue)
            }
        }
    }
}


/** Height shared by every pill in the action row, so they sit on one line. */
private val PillHeight = 36.dp

@Composable
private fun ActionPill(icon: ImageVector, label: String, selected: Boolean = false, mirrorIcon: Boolean = false, onClick: () -> Unit) {
    val extra = StreamTubeTheme.extra
    val bg by animateColorAsState(if (selected) MaterialTheme.colorScheme.primaryContainer else extra.chip, label = "pillBg")
    Row(
        Modifier.height(PillHeight).pressable(onClick = onClick, sink = 0.94f, corner = PillHeight / 2)
            .clip(RoundedCornerShape(PillHeight / 2)).background(bg).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp).graphicsLayer { if (mirrorIcon) scaleX = -1f })
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
private fun LikePill(likes: Long, dislikes: Long, percentage: Boolean, rating: Rating, onLike: () -> Unit, onDislike: () -> Unit) {
    val extra = StreamTubeTheme.extra
    val liked = rating == Rating.Liked
    val disliked = rating == Rating.Disliked
    // The official app's small pop when a thumb is pressed.
    val likeScale = remember { Animatable(1f) }
    val dislikeScale = remember { Animatable(1f) }
    // Only a change pops: opening a video you already liked doesn't.
    val wasLiked = remember { mutableStateOf(liked) }
    val wasDisliked = remember { mutableStateOf(disliked) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    LaunchedEffect(liked) {
        if (liked && !wasLiked.value) {
            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
            likeScale.animateTo(1.35f, tween(120)); likeScale.animateTo(1f, spring(Spring.DampingRatioMediumBouncy))
        }
        wasLiked.value = liked
    }
    LaunchedEffect(disliked) {
        if (disliked && !wasDisliked.value) {
            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
            dislikeScale.animateTo(1.3f, tween(110)); dislikeScale.animateTo(1f, spring(Spring.DampingRatioMediumBouncy))
        }
        wasDisliked.value = disliked
    }
    val shownLikes = if (likes >= 0) likes + (if (liked) 1 else 0) else -1
    Row(Modifier.height(PillHeight).clip(RoundedCornerShape(PillHeight / 2)).background(extra.chip), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.fillMaxHeight().pressable(onClick = onLike, sink = 0.92f, corner = PillHeight / 2).padding(start = 14.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (liked) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp, if (liked) stringResource(R.string.watch_remove_like) else stringResource(R.string.watch_like), Modifier.size(20.dp).scale(likeScale.value))
            if (shownLikes >= 0) {
                Spacer(Modifier.width(6.dp))
                // The count rolls up on a like and down on an unlike.
                androidx.compose.animation.AnimatedContent(
                    shownLikes,
                    transitionSpec = {
                        val up = targetState > initialState
                        (androidx.compose.animation.slideInVertically(tween(180)) { if (up) it else -it } + androidx.compose.animation.fadeIn(tween(180)))
                            .togetherWith(androidx.compose.animation.slideOutVertically(tween(180)) { if (up) -it else it } + androidx.compose.animation.fadeOut(tween(120)))
                    },
                    label = "likes",
                ) { n -> Text(Format.compact(LocalResources.current, n), style = MaterialTheme.typography.labelLarge) }
            }
        }
        Box(Modifier.width(1.dp).height(20.dp).background(extra.divider))
        Row(Modifier.fillMaxHeight().pressable(onClick = onDislike, sink = 0.92f, corner = PillHeight / 2).padding(start = 12.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (disliked) Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown, if (disliked) stringResource(R.string.watch_remove_dislike) else stringResource(R.string.watch_dislike), Modifier.size(20.dp).scale(dislikeScale.value))
            if (dislikes >= 0) {
                Spacer(Modifier.width(6.dp))
                val d = dislikes + (if (disliked) 1 else 0)
                val text = if (percentage && shownLikes + d > 0) String.format(java.util.Locale.US, "%.1f%%", d * 100.0 / (shownLikes.coerceAtLeast(0) + d)) else Format.compact(LocalResources.current, d)
                Text(text, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** A soft pulsing ring, like the official app's highlight when the creator says "like and subscribe". */
@Composable
private fun GlowBox(active: Boolean, shape: androidx.compose.ui.graphics.Shape, content: @Composable () -> Unit) {
    val strength by animateFloatAsState(if (active) 1f else 0f, tween(if (active) 260 else 600), label = "glow")
    val pulse = rememberInfiniteTransition(label = "glowPulse")
    val wave by pulse.animateFloat(0f, 1f, infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "wave")
    val color = MaterialTheme.colorScheme.primary
    Box(
        Modifier.graphicsLayer { val k = 1f + 0.04f * strength * wave; scaleX = k; scaleY = k }
            .then(if (strength > 0.01f) Modifier.border((1.5f + 1.5f * wave).dp, color.copy(alpha = strength * (0.55f + 0.45f * wave)), shape) else Modifier),
    ) { content() }
}

@Composable
private fun CommentsTeaser(count: String?, first: com.streamtube.app.data.innertube.WebComment?, loading: Boolean, disabled: Boolean, onClick: () -> Unit) {
    FocusSurface(
        onClick = onClick, enabled = !disabled, shape = RoundedCornerShape(12.dp), color = StreamTubeTheme.extra.chip,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.watch_comments), style = MaterialTheme.typography.titleSmall)
                if (count != null) { Spacer(Modifier.width(6.dp)); Text(count, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Spacer(Modifier.height(8.dp))
            when {
                disabled -> Text(stringResource(R.string.watch_comments_disabled), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                first != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(first.authorAvatar, 24.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(first.text.ifEmpty { "GIF" }, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                loading -> Box(Modifier.fillMaxWidth(0.8f).height(14.dp).shimmer())
                else -> Text(stringResource(R.string.watch_no_comments), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun plain(text: String, html: Boolean): String =
    if (!html) text else androidx.core.text.HtmlCompat.fromHtml(text, androidx.core.text.HtmlCompat.FROM_HTML_MODE_COMPACT).toString()

// ------------------------------------------------------------------ panels

/**
 * A panel over the watch page (comments, description, chapters, queue). Like YouTube's, it
 * follows the finger down from its handle or title, or from its list once that is scrolled to
 * the top, and closes when let go far or fast enough.
 */
@Composable
fun PanelScaffold(title: String, subtitle: String? = null, onClose: () -> Unit, content: @Composable () -> Unit) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val offset = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
    var height by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(1) }
    val latestClose = androidx.compose.runtime.rememberUpdatedState(onClose)
    fun settle(velocity: Float) {
        scope.launch {
            if (offset.value > height * 0.25f || (velocity > 1200f && offset.value > 0f)) {
                offset.animateTo(height.toFloat(), androidx.compose.animation.core.tween(160))
                latestClose.value()
                offset.snapTo(0f)
            } else offset.animateTo(0f, androidx.compose.animation.core.spring(stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow))
        }
    }
    val connection = androidx.compose.runtime.remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            // While the panel is pulled down, scrolling up first pushes it back.
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (available.y < 0f && offset.value > 0f && source == androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) {
                    val used = maxOf(available.y, -offset.value)
                    scope.launch { offset.snapTo(offset.value + used) }
                    return androidx.compose.ui.geometry.Offset(0f, used)
                }
                return androidx.compose.ui.geometry.Offset.Zero
            }
            // The list is at its top and the finger keeps going down: the panel follows.
            override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (available.y > 0f && source == androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) {
                    scope.launch { offset.snapTo(offset.value + available.y) }
                    return androidx.compose.ui.geometry.Offset(0f, available.y)
                }
                return androidx.compose.ui.geometry.Offset.Zero
            }
            override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                if (offset.value > 0f) { settle(available.y); return available }
                return androidx.compose.ui.unit.Velocity.Zero
            }
        }
    }
    val dragState = androidx.compose.foundation.gestures.rememberDraggableState { d -> scope.launch { offset.snapTo((offset.value + d).coerceAtLeast(0f)) } }
    val dragHeader = Modifier.draggable(dragState, androidx.compose.foundation.gestures.Orientation.Vertical, onDragStopped = { v -> settle(v) })
    Column(
        Modifier.fillMaxSize()
            .onSizeChanged { height = it.height.coerceAtLeast(1) }
            .graphicsLayer { translationY = offset.value.coerceAtLeast(0f) }
            .background(MaterialTheme.colorScheme.background)
            // Without a touch handler of its own, a tap between the panel's controls would reach
            // the page under it and play a video there.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .nestedScroll(connection)
    ) {
        Column(dragHeader) {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.width(36.dp).height(4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)))
            }
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                if (subtitle != null) { Spacer(Modifier.width(8.dp)); Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, stringResource(R.string.watch_close)) }
            }
        }
        Hairline()
        Box(Modifier.weight(1f)) { content() }
    }
}

@Composable
fun DescriptionPanel(d: VideoDetails, votesLikes: Long, onLink: (String) -> Unit, onClose: () -> Unit) {
    val settings = LocalSettings.current
    PanelScaffold(stringResource(R.string.watch_description), onClose = onClose) {
        LazyColumn(contentPadding = PaddingValues(16.dp)) {
            item {
                // Long-press to select and copy, as in YouTube's description.
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(d.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Stat(if (d.likeCount >= 0) Format.compact(LocalResources.current, d.likeCount) else if (votesLikes >= 0) Format.compact(LocalResources.current, votesLikes) else "—", stringResource(R.string.meta_likes_label))
                    if (!settings.hideViewCounts) Stat(if (d.viewCount >= 0) Format.compact(LocalResources.current, d.viewCount) else "—", stringResource(if (d.isLive) R.string.meta_watching_label else R.string.meta_views_label))
                    val date = d.uploadedAt?.let { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, LocalResources.current.configuration.locales[0]).format(java.util.Date(it)) }
                    Stat(date ?: Format.uploadTime(LocalResources.current, null, d.uploadedText) ?: "—", stringResource(R.string.meta_uploaded_label))
                }
                Spacer(Modifier.height(16.dp))
                if (!settings.hideDescription && d.description.isNotBlank()) {
                    Surface(shape = RoundedCornerShape(12.dp), color = StreamTubeTheme.extra.chip, modifier = Modifier.fillMaxWidth()) {
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(rememberRichText(d.description, d.descriptionIsHtml, onLink), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
                        }
                    }
                }
                if (d.tags.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(d.tags.take(12).joinToString("  ") { "#" + it.replace(" ", "") }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                    }
                }
                val extra = listOfNotNull(d.category?.let { stringResource(R.string.watch_category, it) }, d.license?.let { stringResource(R.string.watch_license, it) })
                if (extra.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(extra.joinToString("\n"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun Stat(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun CommentsPanel(vm: WatchViewModel, manager: PlayerManager, onLink: (String) -> Unit, onClose: () -> Unit) {
    val ctrl by vm.comments.collectAsState()
    val c = ctrl ?: return
    val st by c.state.collectAsState()
    val playerState by manager.state.collectAsState()
    val creatorAvatar = playerState.details?.channelAvatar ?: playerState.current?.channelAvatar
    PanelScaffold(stringResource(R.string.watch_comments), subtitle = st.countText, onClose = onClose) {
        com.streamtube.app.ui.screens.comments.CommentsSection(
            c, onLink, progress = manager.progress, onSeek = { manager.seekTo(it) }, creatorAvatar = creatorAvatar,
        )
    }
}

@Composable
fun ChaptersPanel(manager: PlayerManager, d: VideoDetails, onClose: () -> Unit) {
    val progress by manager.progress.collectAsState()
    val current = d.chapters.indexOfLast { it.startSec * 1000 <= progress.positionMs }
    PanelScaffold(stringResource(R.string.watch_chapters), onClose = onClose) {
        LazyColumn(contentPadding = PaddingValues(vertical = 8.dp), state = rememberLazyListState(initialFirstVisibleItemIndex = (current - 1).coerceAtLeast(0))) {
            itemsIndexed(d.chapters) { i, ch ->
                Row(
                    Modifier.fillMaxWidth().background(if (i == current) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent)
                        .clickable { manager.seekTo(ch.startSec * 1000) }.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AsyncImage(ch.thumbnail ?: d.thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.width(112.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(StreamTubeTheme.extra.skeleton))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(ch.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(4.dp))
                        Box(Modifier.clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.15f)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                            Text(Format.position(ch.startSec * 1000), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun QueuePanel(manager: PlayerManager, state: PlayerState, onClose: () -> Unit) {
    PanelScaffold(state.queueTitle ?: stringResource(R.string.watch_queue_title), subtitle = "${state.queueIndex + 1} / ${state.queue.size}", onClose = onClose) {
        LazyColumn(state = rememberLazyListState(initialFirstVisibleItemIndex = (state.queueIndex - 1).coerceAtLeast(0)), contentPadding = PaddingValues(vertical = 8.dp)) {
            itemsIndexed(state.queue, key = { i, v -> "$i-${v.id}" }) { i, v ->
                VideoRow(
                    v, highlighted = i == state.queueIndex, onClick = { manager.playQueueIndex(i) },
                    leading = {
                        Text(if (i == state.queueIndex) "▶" else "${i + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.width(22.dp))
                    },
                )
            }
        }
    }
}


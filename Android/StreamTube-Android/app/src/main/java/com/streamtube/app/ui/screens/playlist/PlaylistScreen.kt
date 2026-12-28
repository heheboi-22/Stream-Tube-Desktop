package com.streamtube.app.ui.screens.playlist

import androidx.compose.ui.platform.LocalResources
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.Button
import com.streamtube.app.ui.components.Spinner
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.streamtube.app.AppContainer
import com.streamtube.app.data.model.PagedResult
import com.streamtube.app.data.model.PlaylistDetails
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.ui.LocalActions
import com.streamtube.app.ui.LocalContainer
import com.streamtube.app.ui.Pager
import com.streamtube.app.ui.components.Avatar
import com.streamtube.app.ui.components.BackTopBar
import com.streamtube.app.ui.components.ErrorState
import com.streamtube.app.ui.components.OnNearEnd
import com.streamtube.app.ui.components.PlaylistThumb
import com.streamtube.app.ui.components.VideoRow
import com.streamtube.app.ui.components.VideoRowSkeleton
import com.streamtube.app.ui.components.shimmer
import com.streamtube.app.util.Format
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class PlaylistViewModel(private val c: AppContainer, private val url: String) : ViewModel() {
    var details: PlaylistDetails? = null
        private set
    val pager = Pager<VideoItem>(
        viewModelScope,
        first = { c.youtube.playlist(url).also { details = it }.let { PagedResult(it.items, it.nextPage) } },
        more = { p -> c.youtube.playlistMore(url, p) },
        dedupeKey = { it.id },
    )
    val saved = c.library.isSaved(url).stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val progress = c.library.progress.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    init { pager.load() }

    fun toggleSave() {
        val d = details ?: return
        viewModelScope.launch { if (saved.value) c.library.unsavePlaylist(url) else c.library.savePlaylist(d) }
    }

    /** Every video of the playlist, fetching the remaining pages first (for Shuffle and downloads). */
    suspend fun all(): List<VideoItem> {
        var guard = 0
        while (!pager.state.value.endReached && pager.state.value.moreError == null && guard++ < 40) {
            pager.loadMore()
            kotlinx.coroutines.delay(50)
            while (pager.state.value.loadingMore) kotlinx.coroutines.delay(50)
        }
        return pager.state.value.items
    }
}

@Composable
fun PlaylistScreen(url: String) {
    val c = LocalContainer.current
    val actions = LocalActions.current
    val vm: PlaylistViewModel = viewModel(key = "playlist:$url") { PlaylistViewModel(c, url) }
    val state by vm.pager.state.collectAsState()
    val saved by vm.saved.collectAsState()
    val progress by vm.progress.collectAsState()
    val listState = rememberLazyListState()
    listState.OnNearEnd { vm.pager.loadMore() }
    val scope = rememberCoroutineScope()
    var shuffling by remember { mutableStateOf(false) }
    val d = vm.details
    val title = d?.name.orEmpty()

    Column(Modifier.fillMaxSize()) {
        BackTopBar(if (listState.firstVisibleItemIndex > 0) title else "") {
            IconButton(onClick = { vm.toggleSave(); actions.toast(if (saved) "Removed from library" else "Saved to library") }, enabled = d != null) {
                Icon(if (saved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder, if (saved) "Remove from library" else "Save to library")
            }
            IconButton(onClick = { actions.share(title, url) }) { Icon(Icons.Outlined.Share, "Share") }
        }
        when {
            state.loading -> Column {
                Column(Modifier.padding(16.dp)) {
                    Box(Modifier.fillMaxWidth().height(190.dp).shimmer(RoundedCornerShape(12.dp)))
                    Spacer(Modifier.height(14.dp))
                    Box(Modifier.fillMaxWidth(0.7f).height(22.dp).shimmer())
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth(0.4f).height(14.dp).shimmer())
                }
                repeat(4) { VideoRowSkeleton() }
            }
            state.error != null && state.items.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ErrorState(state.error!!, onRetry = { vm.pager.load(refresh = true) })
            }
            else -> LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
                item(key = "header") {
                    if (d != null) PlaylistHeader(d, state.items, shuffling,
                        onPlay = { state.items.firstOrNull()?.let { actions.playVideo(it, state.items, d.name) } },
                        onShuffle = {
                            shuffling = true
                            scope.launch {
                                val all = vm.all().shuffled()
                                shuffling = false
                                all.firstOrNull()?.let { actions.playVideo(it, all, d.name) }
                            }
                        },
                    )
                }
                itemsIndexed(state.items, key = { _, v -> v.id }) { i, v ->
                    VideoRow(
                        v, progress = progress[v.id] ?: 0f, queue = state.items, queueTitle = title,
                        leading = {
                            Text("${i + 1}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(24.dp))
                        },
                    )
                }
                if (state.loadingMore) item { Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { Spinner(Modifier.size(28.dp)) } }
                if (state.moreError != null) item { ErrorState(state.moreError!!, onRetry = { vm.pager.retryMore() }) }
            }
        }
    }
}

@Composable
private fun PlaylistHeader(d: PlaylistDetails, items: List<VideoItem>, shuffling: Boolean, onPlay: () -> Unit, onShuffle: () -> Unit) {
    val actions = LocalActions.current
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        PlaylistThumb(d.thumbnail ?: items.firstOrNull()?.thumbnail, d.count, Modifier.fillMaxWidth(), RoundedCornerShape(12.dp))
        Spacer(Modifier.height(14.dp))
        Text(d.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        if (d.uploader.isNotBlank()) Row(
            Modifier.clickable(enabled = d.uploaderUrl != null) { d.uploaderUrl?.let { actions.openChannel(it, d.uploader) } }.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(d.uploaderAvatar, 24.dp)
            Spacer(Modifier.width(8.dp))
            Text("by " + d.uploader, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            Format.meta("Playlist", if (d.count >= 0) Format.videos(LocalResources.current, d.count.toLong()) else null),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (d.description.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                d.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.animateContentSize().clickable { expanded = !expanded },
            )
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onPlay, enabled = items.isNotEmpty(), modifier = Modifier.weight(1f), shape = RoundedCornerShape(20.dp)) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(20.dp)); Spacer(Modifier.width(6.dp)); Text("Play all")
            }
            FilledTonalButton(onClick = onShuffle, enabled = items.isNotEmpty() && !shuffling, modifier = Modifier.weight(1f), shape = RoundedCornerShape(20.dp)) {
                if (shuffling) Spinner(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Icon(Icons.Outlined.Shuffle, null, Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp)); Text("Shuffle")
            }
        }
    }
}


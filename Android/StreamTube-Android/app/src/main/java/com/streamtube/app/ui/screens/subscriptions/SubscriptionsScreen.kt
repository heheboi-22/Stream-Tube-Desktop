package com.streamtube.app.ui.screens.subscriptions

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Subscriptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.streamtube.app.AppContainer
import com.streamtube.app.data.ContentFilter
import com.streamtube.app.data.db.Subscription
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.ui.LocalActions
import com.streamtube.app.ui.LocalContainer
import com.streamtube.app.ui.LocalSettings
import com.streamtube.app.ui.components.Avatar
import com.streamtube.app.ui.components.ChipRow
import com.streamtube.app.ui.components.HideOnScrollScaffold
import com.streamtube.app.ui.components.MainTopBar
import com.streamtube.app.ui.components.StateMessage
import com.streamtube.app.ui.components.VideoCard
import com.streamtube.app.ui.components.VideoCardSkeleton
import com.streamtube.app.ui.screens.home.ShortsShelf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class RefreshState(val running: Boolean = false, val done: Int = 0, val total: Int = 0, val failed: Int = 0)

class SubscriptionsViewModel(private val c: AppContainer) : ViewModel() {
    val subscriptions = c.library.subscriptions.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val feed = c.feed.feed.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val progress = c.library.progress.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val filter = combine(c.settings.settings, c.library.blocked, c.library.history) { s, blocked, history ->
        ContentFilter(s, blocked.map { it.url }.toSet(), history.map { it.videoId }.toSet())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val grid = androidx.compose.foundation.lazy.grid.LazyGridState()

    private val _refresh = MutableStateFlow(RefreshState())
    val refresh: StateFlow<RefreshState> = _refresh.asStateFlow()
    private var refreshedOnce = false

    fun refreshIfStale(subs: List<Subscription>) {
        if (refreshedOnce || subs.isEmpty()) return
        refreshedOnce = true
        if (System.currentTimeMillis() - c.feed.lastRefresh > 30 * 60_000L) refresh()
    }

    fun refresh() {
        if (_refresh.value.running) return
        refreshedOnce = true
        _refresh.value = RefreshState(running = true)
        viewModelScope.launch {
            val failed = c.feed.refresh { done, total -> _refresh.value = RefreshState(true, done, total) }
            _refresh.value = RefreshState(false, failed = failed)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SubscriptionsScreen() {
    val c = LocalContainer.current
    val actions = LocalActions.current
    val settings = LocalSettings.current
    val vm: SubscriptionsViewModel = viewModel { SubscriptionsViewModel(c) }
    val subs by vm.subscriptions.collectAsState()
    val feed by vm.feed.collectAsState()
    val refresh by vm.refresh.collectAsState()
    val progress by vm.progress.collectAsState()
    val filter by vm.filter.collectAsState()
    var chip by rememberSaveable { mutableIntStateOf(0) }
    val chips = listOf("All", "Today", "Videos", "Shorts", "Live")

    LaunchedEffect(subs) { subs?.let { vm.refreshIfStale(it) } }
    com.streamtube.app.ui.OnTabReselect(com.streamtube.app.ui.SubscriptionsRoute) {
        val g = vm.grid
        if (g.firstVisibleItemIndex == 0 && g.firstVisibleItemScrollOffset == 0) vm.refresh()
        else if (g.firstVisibleItemIndex > 12) g.scrollToItem(0) else g.animateScrollToItem(0)
    }
    // A new chip starts from the top.
    LaunchedEffect(chip) { if (vm.grid.firstVisibleItemIndex > 0) vm.grid.scrollToItem(0) }
    LaunchedEffect(refresh.failed, refresh.running) {
        if (!refresh.running && refresh.failed > 0) actions.toast("${refresh.failed} channel${if (refresh.failed == 1) "" else "s"} couldn't be refreshed")
    }

    HideOnScrollScaffold(header = {
        Column {
            MainTopBar()
            val list = subs.orEmpty()
            if (list.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LazyRow(Modifier.weight(1f), contentPadding = PaddingValues(start = 8.dp, end = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        items(list, key = { it.channelUrl }) { s -> ChannelBubble(s) { actions.openChannel(s.channelUrl, s.name) } }
                    }
                    TextButton(onClick = { actions.openSubscriptionsManager() }) { Text("All") }
                }
                ChipRow(chips, chip, { chip = it }, Modifier.padding(bottom = 8.dp))
            }
            AnimatedVisibility(refresh.running, enter = expandVertically(), exit = shrinkVertically()) {
                val f = if (refresh.total > 0) refresh.done.toFloat() / refresh.total else 0f
                LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth().height(2.dp))
            }
        }
    }) { padding ->
        val list = subs
        when {
            list == null -> Unit
            list.isEmpty() -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                StateMessage(
                    Icons.Outlined.Subscriptions, "No subscriptions yet",
                    "Subscribe to channels to see their latest videos here, or import your subscriptions from YouTube, NewPipe or FreeTube.",
                    actionLabel = "Import subscriptions", onAction = { actions.openSettings("backup") },
                )
            }
            else -> {
                val all = feed.orEmpty()
                val visible = remember(all, filter, chip) {
                    val dayAgo = System.currentTimeMillis() - 86_400_000L
                    val base = filter?.apply(all, allowShorts = true)?.filterIsInstance<VideoItem>() ?: all
                    when (chip) {
                        1 -> base.filter { (it.uploadedAt ?: 0) >= dayAgo }
                        2 -> base.filter { !it.isShort && !it.isLive }
                        3 -> base.filter { it.isShort }
                        4 -> base.filter { it.isLive || it.isUpcoming }
                        else -> base
                    }
                }
                val gridState = vm.grid
                val columns = if (settings.gridColumns > 0) GridCells.Fixed(settings.gridColumns) else GridCells.Adaptive(340.dp)
                com.streamtube.app.ui.components.RefreshBox(refresh.running && all.isNotEmpty(), { vm.refresh() }, padding.calculateTopPadding(), Modifier.fillMaxSize()) {
                    when {
                        feed == null || (all.isEmpty() && refresh.running) -> LazyVerticalGrid(columns, contentPadding = padding, userScrollEnabled = false) {
                            items(4) { VideoCardSkeleton() }
                        }
                        visible.isEmpty() -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                            StateMessage(Icons.Outlined.Subscriptions, "Nothing new", "Pull down to check for new videos.")
                        }
                        else -> {
                            val shorts = if (chip == 0 && !settings.hideShorts) visible.filter { it.isShort }.take(12) else emptyList()
                            val regular = if (chip == 3) visible else visible.filter { !it.isShort }
                            LazyVerticalGrid(columns, state = gridState, contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 16.dp), modifier = Modifier.fillMaxSize()) {
                                val head = if (shorts.isNotEmpty()) regular.take(3) else regular
                                items(head, key = { it.id }) { VideoCard(it, Modifier.animateItem(), progress = progress[it.id] ?: 0f) }
                                if (shorts.isNotEmpty()) {
                                    item(span = { GridItemSpan(maxLineSpan) }, key = "shelf") { ShortsShelf(shorts) }
                                    items(regular.drop(3), key = { it.id }) { VideoCard(it, Modifier.animateItem(), progress = progress[it.id] ?: 0f) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelBubble(s: Subscription, onClick: () -> Unit) {
    Column(
        Modifier.width(68.dp).clickable(onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Avatar(s.avatar, 52.dp)
        Spacer(Modifier.height(4.dp))
        Text(
            s.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

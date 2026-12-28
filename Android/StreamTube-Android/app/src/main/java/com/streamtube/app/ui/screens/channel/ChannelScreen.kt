package com.streamtube.app.ui.screens.channel

import androidx.compose.ui.platform.LocalResources
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.RssFeed
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.VideoLibrary
import com.streamtube.app.ui.components.Spinner
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.streamtube.app.AppContainer
import com.streamtube.app.data.ContentFilter
import com.streamtube.app.data.model.ChannelDetails
import com.streamtube.app.data.model.ChannelTab
import com.streamtube.app.data.model.ContentItem
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.ui.FocusSurface
import com.streamtube.app.ui.LocalActions
import com.streamtube.app.ui.LocalContainer
import com.streamtube.app.ui.LocalSettings
import com.streamtube.app.ui.Pager
import com.streamtube.app.ui.components.Avatar
import com.streamtube.app.ui.components.ContentItemRow
import com.streamtube.app.ui.components.ErrorState
import com.streamtube.app.ui.components.OnNearEnd
import com.streamtube.app.ui.components.ShortCard
import com.streamtube.app.ui.components.StateMessage
import com.streamtube.app.ui.components.shimmer
import com.streamtube.app.ui.components.VerifiedBadge
import com.streamtube.app.ui.components.VideoCard
import com.streamtube.app.ui.components.VideoCardSkeleton
import com.streamtube.app.ui.components.VideoRowSkeleton
import com.streamtube.app.ui.components.rememberRichText
import com.streamtube.app.ui.describe
import com.streamtube.app.ui.theme.StreamTubeTheme
import com.streamtube.app.util.Format
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class ChannelViewModel(private val c: AppContainer, private val url: String) : ViewModel() {
    private val _details = MutableStateFlow<ChannelDetails?>(null)
    val details: StateFlow<ChannelDetails?> = _details.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    val subscribed = c.library.isSubscribed(url).stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val blocked = c.library.blocked.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val progress = c.library.progress.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val filter = combine(c.settings.settings, c.library.history) { s, history ->
        ContentFilter(s, emptySet(), history.map { it.videoId }.toSet())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val pagers = HashMap<String, Pager<ContentItem>>()
    private val _home = MutableStateFlow(HomeState())
    internal val home: StateFlow<HomeState> = _home.asStateFlow()
    private var homeJob: kotlinx.coroutines.Job? = null

    internal fun loadHome(channelId: String, force: Boolean = false) {
        if (!force && (_home.value.home != null || homeJob?.isActive == true)) return
        _home.value = HomeState()
        homeJob = viewModelScope.launch {
            _home.value = try {
                HomeState(com.streamtube.app.data.innertube.YouTubeWeb.channelHome(channelId))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                HomeState(error = describe(e))
            }
        }
    }

    init { load() }

    fun load() {
        _error.value = null
        viewModelScope.launch {
            try {
                val d = c.youtube.channel(url)
                _details.value = d
                // Keep the stored avatar and name fresh for subscribed channels.
                if (subscribed.value && d.avatar != null) c.db.subscriptions().setAvatar(url, d.avatar)
            } catch (e: Exception) {
                _error.value = describe(e)
            }
        }
    }

    fun pager(tab: ChannelTab): Pager<ContentItem> = pagers.getOrPut(tab.name) {
        Pager(viewModelScope, { c.youtube.channelTab(tab.handler!!) }, { p -> c.youtube.channelTabMore(tab.handler!!, p) }, { it.key })
    }

    fun toggleSubscribe() {
        val d = _details.value ?: return
        viewModelScope.launch {
            c.engagement.subscribe(url, d.name, d.avatar, !subscribed.value)
        }
    }

    fun toggleBlock(name: String) {
        viewModelScope.launch {
            if (blocked.value.any { it.url == url }) c.library.unblock(url) else c.library.block(url, name)
        }
    }
}

@Composable
fun ChannelScreen(url: String, name: String?) {
    val c = LocalContainer.current
    val actions = LocalActions.current
    val vm: ChannelViewModel = viewModel(key = "channel:$url") { ChannelViewModel(c, url) }
    val details by vm.details.collectAsState()
    val error by vm.error.collectAsState()
    val subscribed by vm.subscribed.collectAsState()
    val blocked by vm.blocked.collectAsState()
    val isBlocked = blocked.any { it.url == url }
    var menu by remember { mutableStateOf(false) }
    val title = details?.name ?: name.orEmpty()

    // Collapsing header: the banner and channel info scroll away before the tab content does.
    var headerHeight by remember { mutableIntStateOf(0) }
    var offset by remember { mutableFloatStateOf(0f) }
    val connection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y >= 0) return Offset.Zero
                val new = (offset + available.y).coerceIn(-headerHeight.toFloat(), 0f)
                val used = new - offset
                offset = new
                return Offset(0f, used)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y <= 0) return Offset.Zero
                val new = (offset + available.y).coerceIn(-headerHeight.toFloat(), 0f)
                val used = new - offset
                offset = new
                return Offset(0f, used)
            }
        }
    }
    val collapsed = headerHeight > 0 && offset <= -headerHeight * 0.7f

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { actions.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Box(Modifier.weight(1f).padding(start = 4.dp)) {
                androidx.compose.animation.AnimatedVisibility(collapsed || details == null, enter = fadeIn(), exit = fadeOut()) {
                    Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            IconButton(onClick = { actions.openSearch(title) }) { Icon(Icons.Outlined.Search, "Search") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Share") }, { menu = false; actions.share(title, details?.url ?: url) }, leadingIcon = { Icon(Icons.Outlined.Share, null) })
                    DropdownMenuItem({ Text("Open in browser") }, { menu = false; actions.openUrl(details?.url ?: url) }, leadingIcon = { Icon(Icons.Outlined.OpenInBrowser, null) })
                    DropdownMenuItem({ Text("Copy RSS feed link") }, {
                        menu = false
                        val id = details?.id ?: url.substringAfterLast('/')
                        actions.share("$title RSS", "https://www.youtube.com/feeds/videos.xml?channel_id=$id")
                    }, leadingIcon = { Icon(Icons.Outlined.RssFeed, null) })
                    DropdownMenuItem({ Text(if (isBlocked) "Unblock channel" else "Block channel") }, {
                        menu = false
                        vm.toggleBlock(title)
                        actions.toast(if (isBlocked) "$title unblocked" else "Videos from $title won't be shown")
                    }, leadingIcon = { Icon(Icons.Outlined.Block, null) })
                }
            }
        }
        val d = details
        when {
            d == null && error != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ErrorState(error!!, onRetry = { vm.load() }) }
            d == null -> Column { ChannelHeaderSkeleton(); repeat(3) { VideoCardSkeleton() } }
            else -> BoxWithConstraints(Modifier.fillMaxSize().nestedScroll(connection).clip(RoundedCornerShape(0.dp))) {
                val tabs = remember(d) { listOf(ChannelTab("Home", null)) + d.tabs.filter { it.name != "Home" } + ChannelTab("About", null) }
                val pagerState = rememberPagerState { tabs.size }
                val scope = rememberCoroutineScope()
                val full = maxHeight
                val density = LocalDensity.current
                var tabsHeight by remember { mutableIntStateOf(0) }
                Column(
                    Modifier.wrapContentHeight(Alignment.Top, unbounded = true)
                        .offset { IntOffset(0, offset.roundToInt()) }
                ) {
                    Box(Modifier.onSizeChanged { headerHeight = it.height }) {
                        ChannelHeader(d, subscribed, isBlocked, onSubscribe = { vm.toggleSubscribe() }, onAbout = {
                            scope.launch { pagerState.animateScrollToPage(tabs.lastIndex) }
                        })
                    }
                    PrimaryScrollableTabRow(
                        selectedTabIndex = pagerState.currentPage, edgePadding = 8.dp,
                        containerColor = MaterialTheme.colorScheme.background,
                        modifier = Modifier.onSizeChanged { tabsHeight = it.height },
                    ) {
                        tabs.forEachIndexed { i, t ->
                            Tab(pagerState.currentPage == i, onClick = { scope.launch { pagerState.animateScrollToPage(i) } }, text = { Text(t.name) })
                        }
                    }
                    HorizontalPager(pagerState, Modifier.height(full - with(density) { tabsHeight.toDp() }), beyondViewportPageCount = 0) { page ->
                        val tab = tabs[page]
                        when {
                            tab.name == "About" -> AboutTab(d)
                            tab.handler == null -> HomeTab(vm, d)
                            else -> TabContent(vm, tab, d)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelHeader(d: ChannelDetails, subscribed: Boolean, blocked: Boolean, onSubscribe: () -> Unit, onAbout: () -> Unit) {
    val settings = LocalSettings.current
    Column(Modifier.fillMaxWidth()) {
        if (d.banner != null) {
            AsyncImage(
                d.banner, null, contentScale = ContentScale.Crop,
                modifier = Modifier.padding(horizontal = 12.dp).fillMaxWidth().aspectRatio(6.2f).clip(RoundedCornerShape(12.dp)).background(StreamTubeTheme.extra.skeleton),
            )
        }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(d.avatar, 72.dp)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(d.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                    if (d.verified) { Spacer(Modifier.width(6.dp)); VerifiedBadge() }
                }
                val subs = if (!settings.hideSubscriberCounts && d.subscribers >= 0) Format.subscribers(LocalResources.current, d.subscribers) else null
                Text(
                    Format.meta(d.handle, subs), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
            }
        }
        if (d.description.isNotBlank()) {
            Row(Modifier.fillMaxWidth().clickable(onClick = onAbout).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    d.description.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                Text(" ›", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
            }
        }
        Box(Modifier.fillMaxWidth().padding(16.dp)) {
            Box(Modifier.fillMaxWidth()) {
                SubscribeButtonWide(subscribed, onSubscribe)
            }
        }
        if (blocked) Text(
            "You blocked this channel. Its videos are hidden from your feeds.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
        )
    }
}

@Composable
private fun SubscribeButtonWide(subscribed: Boolean, onClick: () -> Unit) {
    val extra = StreamTubeTheme.extra
    val bg by androidx.compose.animation.animateColorAsState(if (subscribed) extra.chip else extra.subscribe, label = "bg")
    val fg by androidx.compose.animation.animateColorAsState(if (subscribed) MaterialTheme.colorScheme.onSurface else extra.onSubscribe, label = "fg")
    FocusSurface(onClick = onClick, shape = RoundedCornerShape(20.dp), color = bg, contentColor = fg, modifier = Modifier.fillMaxWidth().height(40.dp)) {
        Box(contentAlignment = Alignment.Center) {
            androidx.compose.animation.AnimatedContent(subscribed, label = "sub") { s ->
                Text(if (s) "Subscribed" else "Subscribe", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun TabContent(vm: ChannelViewModel, tab: ChannelTab, d: ChannelDetails) {
    val pager = vm.pager(tab)
    LaunchedEffect(pager) { pager.load() }
    val state by pager.state.collectAsState()
    val progress by vm.progress.collectAsState()
    val filter by vm.filter.collectAsState()
    val settings = LocalSettings.current
    val items = remember(state.items, filter, d) {
        val f = filter
        state.items.map { if (it is VideoItem && it.channelAvatar == null) it.copy(channelAvatar = d.avatar, channelName = it.channelName.ifBlank { d.name }, channelUrl = it.channelUrl.ifBlank { d.url }) else it }
            .filter { f == null || f.allows(it, allowShorts = true) }
    }
    val isShorts = tab.name == "Shorts"
    val gridState = rememberLazyGridState()
    gridState.OnNearEnd { pager.loadMore() }
    when {
        state.loading && items.isEmpty() -> Column { repeat(4) { if (isShorts) VideoRowSkeleton() else VideoCardSkeleton() } }
        state.error != null && items.isEmpty() -> ErrorState(state.error!!, onRetry = { pager.load(refresh = true) })
        state.loaded && items.isEmpty() -> StateMessage(Icons.Outlined.VideoLibrary, "Nothing here", "This channel has no ${tab.name.lowercase()} yet.")
        else -> {
            val columns = when {
                isShorts -> GridCells.Adaptive(120.dp)
                settings.gridColumns > 0 -> GridCells.Fixed(settings.gridColumns)
                else -> GridCells.Adaptive(340.dp)
            }
            val shorts = remember(items) { items.filterIsInstance<VideoItem>() }
            LazyVerticalGrid(
                columns, state = gridState, modifier = Modifier.fillMaxSize(),
                contentPadding = if (isShorts) PaddingValues(8.dp) else PaddingValues(top = 8.dp, bottom = 16.dp),
                horizontalArrangement = if (isShorts) Arrangement.spacedBy(4.dp) else Arrangement.Start,
                verticalArrangement = if (isShorts) Arrangement.spacedBy(4.dp) else Arrangement.Top,
            ) {
                items(items.size, key = { items[it].key }) { i ->
                    when (val item = items[i]) {
                        is VideoItem -> if (isShorts) ShortCard(item.copy(isShort = true), shorts.map { it.copy(isShort = true) }) else VideoCard(item, progress = progress[item.id] ?: 0f)
                        else -> ContentItemRow(item, progress)
                    }
                }
                if (state.loadingMore) item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { Spinner(Modifier.size(28.dp)) }
                }
                if (state.moreError != null) item(span = { GridItemSpan(maxLineSpan) }) { ErrorState(state.moreError!!, onRetry = { pager.retryMore() }) }
            }
        }
    }
}

@Composable
private fun AboutTab(d: ChannelDetails) {
    val actions = LocalActions.current
    val text = rememberRichText(d.description, isHtml = false) { link -> if (!actions.handleLink(link)) actions.openUrl(link) }
    LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState(), contentPadding = PaddingValues(16.dp)) {
        item {
            Text("Description", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text(if (d.description.isBlank()) AnnotatedPlaceholder else text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.animateContentSize())
            Spacer(Modifier.height(20.dp))
            Text("More info", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            if (d.subscribers >= 0) Text(Format.subscribers(LocalResources.current, d.subscribers), style = MaterialTheme.typography.bodyMedium)
            Text(d.url, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { actions.share(d.name, d.url) }.padding(vertical = 4.dp))
        }
    }
}

private val AnnotatedPlaceholder = androidx.compose.ui.text.AnnotatedString("This channel has no description.")

@Composable
private fun ChannelHeaderSkeleton() {
    Column(Modifier.padding(16.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(6.2f).shimmer())
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(72.dp).shimmer(RoundedCornerShape(50)))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Box(Modifier.fillMaxWidth(0.6f).height(20.dp).shimmer())
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth(0.4f).height(12.dp).shimmer())
            }
        }
        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxWidth().height(40.dp).shimmer(RoundedCornerShape(20.dp)))
    }
}

package com.streamtube.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.streamtube.app.ui.FocusSurface
import com.streamtube.app.ui.theme.StreamTubeTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter

/** Moving highlight used by loading placeholders. */
fun Modifier.shimmer(shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(8.dp)): Modifier = composed {
    val base = StreamTubeTheme.extra.skeleton
    val transition = rememberInfiniteTransition(label = "shimmer")
    val x by transition.animateFloat(
        initialValue = -1f, targetValue = 2f,
        animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart),
        label = "shimmerX",
    )
    val width = with(LocalDensity.current) { 600.dp.toPx() }
    val highlight = base.copy(alpha = (base.alpha * 2.2f).coerceAtMost(1f))
    this.clip(shape).background(
        Brush.linearGradient(
            colors = listOf(base, highlight, base),
            start = Offset(x * width - width / 2, 0f),
            end = Offset(x * width + width / 2, 0f),
        )
    )
}

@Composable
fun Avatar(url: String?, size: Dp, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val m = modifier.size(size).clip(CircleShape).background(StreamTubeTheme.extra.skeleton)
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
    AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = m)
}

@Composable
fun ChipRow(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp),
) {
    LazyRow(
        modifier = modifier,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(labels.size) { i -> Chip(labels[i], i == selected) { onSelect(i) } }
    }
}

@Composable
fun Chip(label: String, selected: Boolean, leading: ImageVector? = null, onClick: () -> Unit) {
    val extra = StreamTubeTheme.extra
    val bg by androidx.compose.animation.animateColorAsState(if (selected) extra.chipSelected else extra.chip, tween(180), label = "chipBg")
    val fg by androidx.compose.animation.animateColorAsState(if (selected) extra.onChipSelected else MaterialTheme.colorScheme.onSurface, tween(180), label = "chipFg")
    Surface(shape = RoundedCornerShape(8.dp), color = bg, contentColor = fg, modifier = Modifier.pressable(onClick = onClick, sink = 0.93f, corner = 8.dp, highlight = false)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) {
                Icon(leading, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
fun ErrorState(message: String, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
    StateMessage(Icons.Outlined.CloudOff, "Something went wrong", message, modifier, if (onRetry != null) "Retry" else null, onRetry)
}

@Composable
fun StateMessage(
    icon: ImageVector,
    title: String,
    message: String? = null,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(88.dp).clip(CircleShape).background(StreamTubeTheme.extra.chip),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        if (!message.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            FilledTonalButton(onClick = onAction, shape = RoundedCornerShape(20.dp), colors = ButtonDefaults.filledTonalButtonColors()) {
                if (actionLabel == "Retry") { Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
                Text(actionLabel)
            }
        }
    }
}

@Composable
fun FullScreenState(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        if (action != null && onAction != null) {
            FocusSurface(onClick = onAction, shape = RoundedCornerShape(18.dp), color = Color.Transparent, border = androidx.compose.foundation.BorderStroke(1.dp, StreamTubeTheme.extra.divider)) {
                Text(action, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
            }
        }
    }
}

/** Calls [onLoadMore] when the list is within a few items of its end. */
@Composable
fun LazyListState.OnNearEnd(buffer: Int = 5, onLoadMore: () -> Unit) {
    val latest by rememberUpdatedState(onLoadMore)
    val near by remember {
        derivedStateOf {
            val info = layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 1 - buffer
        }
    }
    LaunchedEffect(this) { snapshotFlow { near }.distinctUntilChanged().filter { it }.collect { latest() } }
}

@Composable
fun LazyGridState.OnNearEnd(buffer: Int = 6, onLoadMore: () -> Unit) {
    val latest by rememberUpdatedState(onLoadMore)
    val near by remember {
        derivedStateOf {
            val info = layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 1 - buffer
        }
    }
    LaunchedEffect(this) { snapshotFlow { near }.distinctUntilChanged().filter { it }.collect { latest() } }
}

/**
 * Keeps a drag that scrolled the list back to its top from carrying on into a pull to refresh.
 * Only a pull that starts at the top refreshes.
 */
internal class PullFromTopOnly : NestedScrollConnection {
    private var scrolledList = false

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        if (consumed.y > 0f) scrolledList = true
        return if (scrolledList && available.y > 0f) Offset(0f, available.y) else Offset.Zero
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        scrolledList = false
        return Velocity.Zero
    }
}

/**
 * Pull to refresh whose spinner shows below the screen's top bar (which overlays the list), and
 * stays while the refresh runs, like YouTube's.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@androidx.compose.runtime.Composable
fun RefreshBox(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    topInset: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
    content: @androidx.compose.runtime.Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
) {
    val state = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = refreshing, onRefresh = onRefresh, modifier = modifier, state = state,
        indicator = {
            androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.IndicatorBox(
                state = state, isRefreshing = refreshing,
                modifier = Modifier.align(androidx.compose.ui.Alignment.TopCenter).padding(top = topInset),
                containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                val color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                // The arc grows with the pull, then goes on turning while the page refreshes.
                if (refreshing) Spinner(Modifier.size(22.dp), color)
                else androidx.compose.foundation.Canvas(Modifier.size(22.dp)) {
                    val pull = state.distanceFraction.coerceIn(0f, 1f)
                    arc(color.copy(alpha = color.alpha * pull), -90f + pull * 90f, pull * 288f, 2.5.dp)
                }
            }
        },
    ) {
        Box(Modifier.nestedScroll(remember { PullFromTopOnly() }), content = content)
    }
}

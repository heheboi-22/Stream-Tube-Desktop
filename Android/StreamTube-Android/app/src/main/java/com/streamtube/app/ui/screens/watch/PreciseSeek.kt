package com.streamtube.app.ui.screens.watch

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.streamtube.app.R
import com.streamtube.app.data.model.StoryboardSet
import com.streamtube.app.util.Format
import kotlin.math.floor
import kotlin.math.roundToInt

/** How the filmstrip maps to time: one frame of the strip is [frameMs] long. */
internal class FilmScale(board: StoryboardSet?, durationMs: Long) {
    val frameMs: Long = board?.durationPerFrameMs?.toLong()?.takeIf { it > 0 } ?: (durationMs / 100).coerceIn(1_000, 10_000)
    val ratio: Float = if (board != null && board.frameHeight > 0) board.frameWidth.toFloat() / board.frameHeight else 16f / 9f

    /** The time after the strip moves [dx] pixels with the finger: to the left is forward. */
    fun moved(fromMs: Long, dx: Float, frameWidthPx: Float, durationMs: Long): Long =
        (fromMs - dx / frameWidthPx * frameMs).toLong().coerceIn(0, durationMs.coerceAtLeast(0))
}

internal val FilmHeight = 56.dp

/**
 * Precise seeking, as in YouTube's app: a filmstrip that slides under a fixed line. Play goes to
 * the frame under the line; the cross leaves the video where it was.
 */
@Composable
internal fun PreciseSeek(
    positionMs: Long,
    durationMs: Long,
    board: StoryboardSet?,
    bottomPadding: androidx.compose.ui.unit.Dp,
    onDrag: (Float) -> Unit,
    onPlay: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scale = remember(board, durationMs) { FilmScale(board, durationMs) }
    val sheets = remember(board) { mutableStateMapOf<Int, ImageBitmap>() }
    val perPage = if (board != null) (board.framesPerPageX * board.framesPerPageY).coerceAtLeast(1) else 1
    val page = (positionMs / scale.frameMs).toInt() / perPage
    LaunchedEffect(board, page) {
        val b = board ?: return@LaunchedEffect
        val near = listOf(page, page + 1, page - 1).filter { it in b.urls.indices }
        sheets.keys.filter { it !in near }.forEach { sheets.remove(it) }
        for (p in near) if (sheets[p] == null) loadSheet(context, b.urls[p])?.let { sheets[p] = it }
    }
    val drag by rememberUpdatedState(onDrag)
    BackHandler(onBack = onCancel)
    Box(
        modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f))
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .draggable(
                rememberDraggableState { drag(it) }, Orientation.Horizontal,
                onDragStopped = { v ->
                    var last = 0f
                    AnimationState(0f, v).animateDecay(exponentialDecay(frictionMultiplier = 2f)) { drag(value - last); last = value }
                },
            ),
    ) {
        Box(
            Modifier.padding(10.dp).size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.4f)).clickable(onClick = onCancel),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Close, stringResource(R.string.player_cancel), tint = Color.White, modifier = Modifier.size(24.dp)) }
        Box(
            Modifier.align(Alignment.Center).size(60.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.4f)).clickable(onClick = onPlay),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.PlayArrow, stringResource(R.string.player_play), tint = Color.White, modifier = Modifier.size(40.dp)) }
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = bottomPadding), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                Format.position(positionMs), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = 6.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 10.dp, vertical = 3.dp),
            )
            Canvas(Modifier.fillMaxWidth().height(FilmHeight).clipToBounds()) {
                val fw = size.height * scale.ratio
                val at = positionMs.toFloat() / scale.frameMs
                val count = ((durationMs + scale.frameMs - 1) / scale.frameMs).toInt().coerceAtLeast(1)
                val half = size.width / 2f / fw
                val first = floor(at - half).toInt().coerceAtLeast(0)
                val lastFrame = (at + half).toInt().coerceAtMost(count - 1)
                val gap = 1.dp.toPx()
                for (i in first..lastFrame) {
                    val x = size.width / 2f + (i - at) * fw
                    drawRect(Color(0xFF2A2A2A), Offset(x + gap / 2, 0f), Size(fw - gap, size.height))
                    val b = board ?: continue
                    val frame = i.coerceAtMost((b.totalCount - 1).coerceAtLeast(0))
                    val img = sheets[frame / perPage] ?: continue
                    val w = img.width / b.framesPerPageX
                    val h = img.height / b.framesPerPageY
                    val n = frame % perPage
                    drawImage(
                        img, IntOffset(n % b.framesPerPageX * w, n / b.framesPerPageX * h), IntSize(w, h),
                        IntOffset((x + gap / 2).roundToInt(), 0), IntSize((fw - gap).roundToInt(), size.height.roundToInt()),
                    )
                }
                val line = 3.dp.toPx()
                drawRoundRect(Color.White, Offset(size.width / 2f - line / 2f, 0f), Size(line, size.height), CornerRadius(line / 2f))
            }
        }
    }
}

/** Width of one strip frame in pixels, for turning a drag into time. */
@Composable
internal fun filmFrameWidthPx(scale: FilmScale): Float = with(LocalDensity.current) { FilmHeight.toPx() } * scale.ratio

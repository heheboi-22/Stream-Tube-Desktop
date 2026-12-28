package com.streamtube.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private const val TRAVEL = 270f
// With TRAVEL this makes two whole turns, so one cycle runs into the next without a jump.
private const val SPIN = 450f

/**
 * The loading circle: one thin arc in a quiet grey that stretches and catches up with itself as it
 * turns. It fades in after a moment, so short waits don't flash.
 */
@Composable
fun Spinner(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
    strokeWidth: Dp = 2.5.dp,
) {
    val cycle by rememberInfiniteTransition(label = "spinner").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1500, easing = LinearEasing)), label = "spinnerCycle",
    )
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, tween(200, delayMillis = 120)) }
    Canvas(modifier.progressSemantics().defaultMinSize(32.dp, 32.dp)) {
        val head = FastOutSlowInEasing.transform((cycle * 2f).coerceAtMost(1f))
        val tail = FastOutSlowInEasing.transform((cycle * 2f - 1f).coerceAtLeast(0f))
        arc(color.copy(alpha = color.alpha * shown.value), -90f + cycle * SPIN + tail * TRAVEL, 18f + (head - tail) * TRAVEL, strokeWidth)
    }
}

internal fun DrawScope.arc(color: Color, start: Float, sweep: Float, width: Dp) {
    val w = width.toPx()
    val d = size.minDimension - w
    drawArc(
        color, start, sweep, useCenter = false,
        topLeft = Offset((size.width - d) / 2f, (size.height - d) / 2f), size = Size(d, d),
        style = Stroke(w, cap = StrokeCap.Round),
    )
}

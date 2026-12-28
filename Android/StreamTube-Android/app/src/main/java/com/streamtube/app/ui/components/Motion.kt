package com.streamtube.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.streamtube.app.ui.focusRing
import kotlinx.coroutines.launch

/**
 * The app's touch feedback, in place of the Material ripple: while a finger is down the item
 * sinks a little and a soft rounded highlight comes up behind it; on release both spring back.
 * A quick tap still shows the press for a moment, so every tap is seen. A long press also
 * gives a haptic tick.
 *
 * [outset] lets the highlight reach past the item's edges (a card's text has no box of its own),
 * and [sink] is how far it shrinks (0.97 = 3%).
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.pressable(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    sink: Float = 0.97f,
    corner: Dp = 12.dp,
    outset: Dp = 0.dp,
    highlight: Boolean = true,
    role: Role? = Role.Button,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val press = remember { Animatable(0f) }
    val haptics = LocalHapticFeedback.current
    val long by rememberUpdatedState(onLongClick)
    LaunchedEffect(source) {
        var downAt = 0L
        source.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> {
                    downAt = System.currentTimeMillis()
                    launch { press.animateTo(1f, tween(110)) }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> launch {
                    // Hold a quick tap's press long enough to be seen.
                    val held = System.currentTimeMillis() - downAt
                    if (held < 90) kotlinx.coroutines.delay(90 - held)
                    press.animateTo(0f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow))
                }
            }
        }
    }
    val tint = MaterialTheme.colorScheme.onSurface
    this
        .graphicsLayer {
            val k = 1f - (1f - sink) * press.value
            scaleX = k; scaleY = k
        }
        .then(
            if (highlight) Modifier.drawBehind {
                val a = press.value.coerceIn(0f, 1f)
                if (a > 0.001f) {
                    val o = outset.toPx()
                    drawRoundRect(
                        tint.copy(alpha = 0.08f * a),
                        topLeft = Offset(-o, -o),
                        size = Size(size.width + o * 2, size.height + o * 2),
                        cornerRadius = CornerRadius(corner.toPx() + o),
                    )
                }
            } else Modifier
        )
        .focusRing(RoundedCornerShape(corner))
        .combinedClickable(
            interactionSource = source,
            indication = null,
            enabled = enabled,
            role = role,
            onClick = onClick,
            onLongClick = long?.let { l -> { haptics.performHapticFeedback(HapticFeedbackType.LongPress); l() } },
        )
}

/** Shrinks a small control (an icon button, a tab) while it's pressed, without a highlight. */
fun Modifier.pressScale(source: MutableInteractionSource, sink: Float = 0.88f): Modifier = composed {
    val press = remember { Animatable(0f) }
    LaunchedEffect(source) {
        source.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> launch { press.animateTo(1f, tween(90)) }
                is PressInteraction.Release, is PressInteraction.Cancel ->
                    launch { press.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium)) }
            }
        }
    }
    graphicsLayer {
        val k = 1f - (1f - sink) * press.value
        scaleX = k; scaleY = k
    }
}

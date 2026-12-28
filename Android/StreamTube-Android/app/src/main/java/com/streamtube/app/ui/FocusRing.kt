package com.streamtube.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.launch

private val RingWidth = 4.dp
private val InnerWidth = 1.5.dp

/**
 * Corner radius of a ring around a control whose shape is unknown. The ring is clipped by the
 * control, so its corners have to be rounder than the control's own: this clears the 20dp pills
 * used across the app.
 */
private val GuessedCornerRadius = 14.dp

/**
 * Material's ripple only paints a faint state layer when a control is focused. That is hard to
 * follow from a couch with a D-pad, and almost invisible on the light theme (#547), so this
 * indication draws a two-tone ring on top of [indication], usually the ripple: the accent colour
 * outside and the content colour inside, so at least one of them contrasts with any background.
 *
 * @param shape the shape of the control, so that the ring follows its corners. With null the ring
 *   guesses a rounded rectangle, or a circle, from the bounds.
 */
private class FocusRingIndication(
    private val indication: IndicationNodeFactory,
    private val ringColor: Color,
    private val innerColor: Color,
    private val shape: Shape? = null,
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        FocusRingNode(indication.create(interactionSource), interactionSource, ringColor, innerColor, shape)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FocusRingIndication) return false
        return indication == other.indication && ringColor == other.ringColor && innerColor == other.innerColor && shape == other.shape
    }

    override fun hashCode(): Int {
        var result = indication.hashCode()
        result = 31 * result + ringColor.hashCode()
        result = 31 * result + innerColor.hashCode()
        result = 31 * result + (shape?.hashCode() ?: 0)
        return result
    }
}

private class FocusRingNode(
    delegated: DelegatableNode,
    interactionSource: InteractionSource,
    ringColor: Color,
    innerColor: Color,
    shape: Shape?,
) : DelegatingNode() {
    init {
        // A node delegated later sits in front of the ones delegated before it: the ripple draws
        // its state layer over the content, and the ring has to stay in front of that layer.
        delegate(delegated)
        delegate(FocusRingDrawNode(interactionSource, ringColor, innerColor, shape))
    }
}

private class FocusRingDrawNode(
    private val interactionSource: InteractionSource,
    private val ringColor: Color,
    private val innerColor: Color,
    private val shape: Shape?,
) : Modifier.Node(), DrawModifierNode {
    private var focused = false

    override fun onAttach() {
        coroutineScope.launch {
            // Track the Focus interactions by pair, not by a counter: a new subscription does not
            // know about a focus it missed, and an unmatched Unfocus must not leave the state below
            // zero and swallow the next Focus.
            val focusInteractions = mutableListOf<FocusInteraction.Focus>()
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is FocusInteraction.Focus -> focusInteractions.add(interaction)
                    is FocusInteraction.Unfocus -> focusInteractions.remove(interaction.focus)
                }
                val now = focusInteractions.isNotEmpty()
                if (now != focused) {
                    focused = now
                    invalidateDraw()
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (focused) drawFocusRing(ringColor, innerColor, shape, RingWidth.toPx(), InnerWidth.toPx())
    }
}

internal fun DrawScope.drawFocusRing(ringColor: Color, innerColor: Color, shape: Shape?, ringWidth: Float, innerWidth: Float) {
    if (size.width <= ringWidth || size.height <= ringWidth) return
    val ringShape = shape ?: if (abs(size.width - size.height) < 1f) {
        CircleShape
    } else {
        RoundedCornerShape(minOf(GuessedCornerRadius, (min(size.width, size.height) / 2f).toDp()))
    }
    // Each stroke is inset by half its width, so the ring stays inside the control, whatever clips it.
    strokeRing(ringShape, ringColor, ringWidth, inset = ringWidth / 2f)
    strokeRing(ringShape, innerColor, innerWidth, inset = ringWidth + innerWidth / 2f)
}

private fun DrawScope.strokeRing(shape: Shape, color: Color, width: Float, inset: Float) {
    val ringWidth = size.width - 2f * inset
    val ringHeight = size.height - 2f * inset
    if (ringWidth <= 0f || ringHeight <= 0f) return
    val outline = shape.createOutline(Size(ringWidth, ringHeight), layoutDirection, this)
    translate(inset, inset) { drawOutline(outline, color = color, style = Stroke(width)) }
}

/**
 * The same focus ring for components that draw their own ripple instead of using
 * [androidx.compose.foundation.LocalIndication], such as the bottom bar. It has to precede the
 * focusable modifier in the chain.
 */
fun Modifier.focusRing(shape: Shape? = null): Modifier = focusRing(shape) { Size.Unspecified }

/**
 * Draws the ring in front of everything the node draws. [visibleSize] is the size of the control
 * itself when it is smaller than its layout, as with Material's 48dp touch targets.
 */
private fun Modifier.focusRing(shape: Shape?, visibleSize: () -> Size): Modifier = composed {
    val ringColor = MaterialTheme.colorScheme.primary
    val innerColor = MaterialTheme.colorScheme.onSurface
    var focused by remember { mutableStateOf(false) }
    onFocusChanged { focused = it.isFocused }
        .drawWithContent {
            drawContent()
            if (!focused) return@drawWithContent
            val visible = visibleSize().takeIf { it.isSpecified } ?: size
            translate((size.width - visible.width) / 2f, (size.height - visible.height) / 2f) {
                with(object : DrawScope by this {
                    override val size = visible
                }) {
                    drawFocusRing(ringColor, innerColor, shape, RingWidth.toPx(), InnerWidth.toPx())
                }
            }
        }
}

/** The app-wide indication: the normal ripple with a focus ring for D-pad and keyboard navigation. */
@Composable
fun rememberFocusRingIndication(shape: Shape? = null): IndicationNodeFactory = rememberRing(ripple(), shape)

/**
 * [clickable] with the app's indication and a ring that follows [shape]. Use it for strongly
 * rounded controls, where the ring the indication has to guess from the bounds is a compromise.
 */
@Composable
fun Modifier.focusClickable(shape: Shape, enabled: Boolean = true, role: Role? = null, onClick: () -> Unit): Modifier {
    val interactionSource = remember { MutableInteractionSource() }
    return clickable(
        interactionSource = interactionSource,
        indication = rememberFocusRingIndication(shape),
        enabled = enabled,
        role = role,
        onClick = onClick,
    )
}

/**
 * A clickable Material [Surface] with a focus ring that follows [shape]. [Surface] draws only a
 * ripple, and it draws the ripple's state layer over its content, so the ring is drawn by a
 * modifier in front of the Surface. Material also reserves a 48dp touch target around small
 * controls, so the content reports the size of the control itself for the ring to follow.
 */
@Composable
fun FocusSurface(
    onClick: () -> Unit,
    shape: Shape,
    color: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentColor: Color = contentColorFor(color),
    border: BorderStroke? = null,
    content: @Composable () -> Unit,
) {
    var visibleSize by remember { mutableStateOf(Size.Unspecified) }
    Surface(
        onClick = onClick,
        modifier = modifier.focusRing(shape) { visibleSize },
        enabled = enabled,
        shape = shape,
        color = color,
        contentColor = contentColor,
        border = border,
    ) {
        Box(
            Modifier.onSizeChanged { visibleSize = Size(it.width.toFloat(), it.height.toFloat()) },
            propagateMinConstraints = true,
        ) { content() }
    }
}

@Composable
private fun rememberRing(indication: IndicationNodeFactory, shape: Shape?): IndicationNodeFactory {
    val ringColor = MaterialTheme.colorScheme.primary
    val innerColor = MaterialTheme.colorScheme.onSurface
    return remember(indication, ringColor, innerColor, shape) { FocusRingIndication(indication, ringColor, innerColor, shape) }
}

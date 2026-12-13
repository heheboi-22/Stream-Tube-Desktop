package com.streamtube.app.ui.screens.watch

import android.graphics.Color
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView

/** The video picture and captions. Controls are drawn in Compose on top of it. */
@Composable
fun VideoSurface(
    player: Player,
    modifier: Modifier = Modifier,
    zoom: Boolean = false,
    captionScale: Float = 1f,
    captionBackground: Boolean = true,
    showCaptions: Boolean = true,
) {
    AndroidView(
        factory = { ctx ->
            (android.view.LayoutInflater.from(ctx).inflate(com.streamtube.app.R.layout.player_texture_view, null, false) as PlayerView).apply {
                useController = false
                this.player = player
            }
        },
        update = { view ->
            if (view.player !== player) view.player = player
            view.resizeMode = if (zoom) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            view.subtitleView?.apply {
                visibility = if (showCaptions) android.view.View.VISIBLE else android.view.View.INVISIBLE
                setApplyEmbeddedStyles(false)
                setApplyEmbeddedFontSizes(false)
                setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * captionScale)
                setStyle(
                    CaptionStyleCompat(
                        Color.WHITE,
                        if (captionBackground) Color.argb(190, 8, 8, 8) else Color.TRANSPARENT,
                        Color.TRANSPARENT,
                        if (captionBackground) CaptionStyleCompat.EDGE_TYPE_NONE else CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                        Color.BLACK,
                        Typeface.create("sans-serif-medium", Typeface.NORMAL),
                    )
                )
            }
        },
        onRelease = { it.player = null },
        modifier = modifier,
    )
}

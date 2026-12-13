package com.streamtube.app.ui.icons

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Subscriptions
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** The app's navigation icons. */
object AppIcons {
    /** Shorts: a portrait video card with a play mark, and the next card peeking out behind it. */
    val Shorts: ImageVector by lazy { shorts(filled = true) }
    val ShortsOutlined: ImageVector by lazy { shorts(filled = false) }
    val Home = Icons.Filled.Home
    val HomeOutlined = Icons.Outlined.Home
    val Subs = Icons.Filled.Subscriptions
    val SubsOutlined = Icons.Outlined.Subscriptions
    val Library = Icons.Filled.VideoLibrary
    val LibraryOutlined = Icons.Outlined.VideoLibrary
}

private fun shorts(filled: Boolean): ImageVector =
    ImageVector.Builder(if (filled) "ShortsFilled" else "ShortsOutlined", 24.dp, 24.dp, 24f, 24f).apply {
        val ink = SolidColor(Color.Black)
        // The next card, peeking out above and to the right.
        path(stroke = ink, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(8.6f, 2.6f)
            horizontalLineTo(17.2f)
            arcTo(2.4f, 2.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 19.6f, y1 = 5f)
            verticalLineTo(16.4f)
        }
        if (filled) {
            // Solid card with the play mark cut out.
            path(fill = ink, pathFillType = PathFillType.EvenOdd) {
                roundRect(3.6f, 6f, 12.6f, 16.4f, 2.8f)
                playMark()
            }
        } else {
            path(stroke = ink, strokeLineWidth = 1.9f, strokeLineJoin = StrokeJoin.Round) {
                roundRect(4.55f, 6.95f, 10.7f, 14.5f, 2.2f)
            }
            path(fill = ink, stroke = ink, strokeLineWidth = 0.8f, strokeLineJoin = StrokeJoin.Round) { playMark() }
        }
    }.build()

private fun PathBuilder.playMark() {
    moveTo(8.3f, 10.9f)
    lineTo(12.9f, 14.2f)
    lineTo(8.3f, 17.5f)
    close()
}

private fun PathBuilder.roundRect(x: Float, y: Float, w: Float, h: Float, r: Float) {
    moveTo(x + r, y)
    horizontalLineTo(x + w - r)
    arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = x + w, y1 = y + r)
    verticalLineTo(y + h - r)
    arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = x + w - r, y1 = y + h)
    horizontalLineTo(x + r)
    arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = x, y1 = y + h - r)
    verticalLineTo(y + r)
    arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = x + r, y1 = y)
    close()
}

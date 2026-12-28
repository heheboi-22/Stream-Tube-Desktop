package com.streamtube.app.ui.screens.watch

import android.text.Layout
import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.ui.SubtitleView

/** How far from the side edge captions sit when aligned left or right. */
private const val SIDE_MARGIN = 0.05f

/** Maps an unknown saved value to the middle, like the desktop player. */
fun normalizeCaptionAlign(value: String): String = when (value) {
    "left", "right" -> value
    else -> "center"
}

/** Moves a text cue to the chosen side by overriding where its box is anchored. */
fun alignCaptionCue(cue: Cue, align: String): Cue {
    if (cue.bitmap != null || cue.text.isNullOrEmpty()) return cue
    val b = cue.buildUpon().setSize(Cue.DIMEN_UNSET)
    when (normalizeCaptionAlign(align)) {
        "left" -> b
            .setTextAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMultiRowAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setPosition(SIDE_MARGIN)
            .setPositionAnchor(Cue.ANCHOR_TYPE_START)
        "right" -> b
            .setTextAlignment(Layout.Alignment.ALIGN_OPPOSITE)
            .setMultiRowAlignment(Layout.Alignment.ALIGN_OPPOSITE)
            .setPosition(1f - SIDE_MARGIN)
            .setPositionAnchor(Cue.ANCHOR_TYPE_END)
        else -> b
            .setTextAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMultiRowAlignment(Layout.Alignment.ALIGN_CENTER)
            .setPosition(0.5f)
            .setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
    }
    return b.build()
}

/** Redraws each caption on the chosen side, after the player view has drawn it where the track put it. */
class CaptionAligner(private val view: SubtitleView, align: String) : Player.Listener {
    private var cues: List<Cue> = emptyList()
    var align: String = normalizeCaptionAlign(align)
        set(value) {
            val normalized = normalizeCaptionAlign(value)
            if (field == normalized) return
            field = normalized
            draw()
        }

    override fun onCues(cueGroup: CueGroup) {
        cues = cueGroup.cues
        draw()
    }

    private fun draw() = view.setCues(cues.map { alignCaptionCue(it, align) })
}

package com.streamtube.app

import androidx.compose.ui.unit.dp
import com.streamtube.app.ui.RotationExit
import com.streamtube.app.ui.screens.watch.expandedVideoHeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Leaving fullscreen by turning the device upright (#488). */
class RotationExitTest {
    @Test fun phoneTurnedUprightAfterLandscapeCounts() {
        val r = RotationExit(naturalLandscape = false)
        assertFalse(r.onAngle(270))
        assertTrue(r.onAngle(5))
        assertTrue(r.onAngle(355))
    }

    @Test fun enteringFullscreenWhileUprightDoesNotCount() {
        val r = RotationExit(naturalLandscape = false)
        repeat(5) { assertFalse(r.onAngle(0)) }
    }

    @Test fun aDiagonalIsNotUpright() {
        val r = RotationExit(naturalLandscape = false)
        r.onAngle(90)
        assertFalse(r.onAngle(45))
        assertTrue(r.onAngle(15))
    }

    @Test fun tabletPortraitIsNinetyDegreesOff() {
        val r = RotationExit(naturalLandscape = true)
        assertFalse(r.onAngle(0))
        assertFalse(r.onAngle(5))
        assertTrue(r.onAngle(268))
        assertTrue(RotationExit(naturalLandscape = true, startArmed = true).onAngle(92))
    }

    @Test fun unknownAngleIsIgnored() {
        val r = RotationExit(naturalLandscape = false)
        r.onAngle(90)
        assertFalse(r.onAngle(-1))
        assertTrue(r.onAngle(0))
    }

    @Test fun startingSidewaysCountsAsArmed() {
        assertTrue(RotationExit(naturalLandscape = false, startArmed = true).onAngle(0))
        assertFalse(RotationExit(naturalLandscape = false).onAngle(0))
    }

    @Test fun expandedVideoHeightDoesNotCrashOn16By9LandscapeTransition() {
        // 16:9 phone (360x640dp) rotated to landscape (640x360dp) before fs flips true.
        assertEquals(216f, expandedVideoHeight(fs = false, wide = false, fullH = 360.dp, videoWExpanded = 640.dp, aspect = 16f / 9f).value, 0.01f)
        assertEquals(360f, expandedVideoHeight(fs = true, wide = false, fullH = 360.dp, videoWExpanded = 640.dp, aspect = 16f / 9f).value, 0.01f)
        assertEquals(202.5f, expandedVideoHeight(fs = false, wide = false, fullH = 640.dp, videoWExpanded = 360.dp, aspect = 16f / 9f).value, 0.01f)
        assertEquals(384f, expandedVideoHeight(fs = false, wide = false, fullH = 640.dp, videoWExpanded = 360.dp, aspect = 0.5625f).value, 0.01f)
        assertEquals(0f, expandedVideoHeight(fs = false, wide = false, fullH = 0.dp, videoWExpanded = 640.dp, aspect = 16f / 9f).value, 0.01f)
        assertEquals(90f, expandedVideoHeight(fs = false, wide = false, fullH = 150.dp, videoWExpanded = 400.dp, aspect = 16f / 9f).value, 0.01f)
    }
}

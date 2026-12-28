package com.streamtube.app

import com.streamtube.app.data.update.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {
    @Test
    fun extractsVersionFromApkName() {
        assertEquals("1.0.0", AppUpdater.extractApkVersion("StreamTube-Android-1.0.0.apk"))
        assertEquals("1.2.3-beta.1", AppUpdater.extractApkVersion("StreamTube-Android-1.2.3-beta.1.apk"))
        assertEquals(null, AppUpdater.extractApkVersion("StreamTube-Android.apk"))
    }

    @Test
    fun releaseNotesReadAsPlainText() {
        val notes = "## Stream Tube for Android 1.2.4\n\nDownload **StreamTube-Android-1.2.4.apk** below.\n\n### Fixed\n- **Captions** work (`vtt`, [#659](https://example.com)).\n"
        assertEquals("Fixed\n• Captions work (vtt, #659).", AppUpdater.plainNotes(notes))
    }

    @Test
    fun comparesVersionsProperly() {
        assertTrue(AppUpdater.isNewer("1.0.1", "1.0.0"))
        assertTrue(AppUpdater.isNewer("v1.1.0", "1.0.0"))
        assertTrue(AppUpdater.isNewer("1.0.0", "1.0.0-beta.1"))
        assertFalse(AppUpdater.isNewer("1.0.0", "1.0.0"))
        assertFalse(AppUpdater.isNewer("1.0.0-alpha", "1.0.0"))
    }
}

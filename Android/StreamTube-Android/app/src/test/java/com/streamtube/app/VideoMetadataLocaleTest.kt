package com.streamtube.app

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.streamtube.app.R
import com.streamtube.app.data.YouTubeRepository
import com.streamtube.app.data.innertube.J
import com.streamtube.app.util.Format
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.Localization
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class VideoMetadataLocaleTest {
    private fun resources(language: String) = ApplicationProvider.getApplicationContext<Context>().let { ctx ->
        ctx.createConfigurationContext(Configuration(ctx.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }).resources
    }

    @Test fun compactCountersFollowLocaleChanges() {
        val en = resources("en")
        val ru = resources("ru")
        assertEquals("1.2M", Format.compact(en, 1_200_000))
        org.junit.Assert.assertTrue(Format.compact(ru, 1200).let { "1,2" in it && "тыс" in it })
        assertEquals("1.2K", Format.compact(en, 1200))
        assertEquals("999", Format.compact(ru, 999))
        assertEquals("", Format.compact(ru, -1))
        assertEquals("2147483651 видео", Format.videos(ru, 2_147_483_651L))
    }

    @Test fun blankContentLanguageFollowsTheDeviceLocale() {
        val previous = NewPipe.getPreferredLocalization() to NewPipe.getPreferredContentCountry()
        val previousLocale = Locale.getDefault()
        try {
            // A non-English device locale catches a fallback to NewPipe's English default.
            Locale.setDefault(Locale.forLanguageTag("ru-RU"))
            YouTubeRepository().setLocale("", "")
            assertEquals(Localization("ru", "RU"), NewPipe.getPreferredLocalization())
            assertEquals("RU", NewPipe.getPreferredContentCountry().countryCode)
        } finally {
            Locale.setDefault(previousLocale)
            NewPipe.setupLocalization(previous.first, previous.second)
        }
    }

    @Test fun russianLibraryAndWatchStringsAreTranslated() {
        val ru = resources("ru")
        assertEquals("История", ru.getString(R.string.library_history))
        assertEquals("Управление аккаунтом", ru.getString(R.string.library_manage_account))
        assertEquals("Подписаться", ru.getString(R.string.action_subscribe))
        assertEquals("Посмотреть позже", ru.getString(R.string.playlist_watch_later))
        assertEquals("Поделиться", ru.getString(R.string.watch_share))
        assertEquals("Ещё видео", ru.getString(R.string.watch_more_videos))
        assertEquals("Сохранить", ru.getString(R.string.watch_save))
        assertEquals("Комментарии", ru.getString(R.string.watch_comments))
        assertEquals("Полный экран", ru.getString(R.string.player_fullscreen))
        assertEquals("Реклама", ru.getString(R.string.sb_category_sponsor))
        assertEquals("Пропускать автоматически", ru.getString(R.string.sb_action_skip))
    }

    @Test fun countersUseTheAppLocale() {
        val ru = resources("ru")
        val en = resources("en")
        assertEquals("1 просмотр", Format.views(ru, 1))
        assertEquals("22 просмотра", Format.views(ru, 22))
        assertEquals("11 просмотров", Format.views(ru, 11))
        org.junit.Assert.assertTrue(Format.views(ru, 1001).endsWith(" просмотров"))
        assertEquals("1 view", Format.views(en, 1))
        assertEquals("2 subscribers", Format.subscribers(en, 2))
        assertEquals("Смотрят: 2", Format.watching(ru, 2))
        assertEquals("", Format.views(ru, -1))
    }

    @Test fun fallbackKeepsTheServerUnitAndLeavesCalendarDatesAlone() {
        val ru = resources("ru")
        val now = 40L * 86_400_000
        for (text in listOf("12 jun 2025", "12 juin 2025", "12 de junio de 2025", "12 dic 2025", "12 Dezember 2025")) {
            org.junit.Assert.assertNull(J.parseRelativeTime(text, now))
            assertEquals(text, Format.uploadTime(ru, null, text, now))
        }
        val text = "12 days ago"
        assertEquals("12 дней назад", Format.uploadTime(ru, null, text, now))
        val derivedTimestamp = requireNotNull(J.parseRelativeTime(text, now))
        assertEquals("12 дней назад", Format.uploadTime(ru, derivedTimestamp, text, now))
        assertEquals("2 недели назад", Format.uploadTime(ru, derivedTimestamp, text, now + 4 * 86_400_000L))
    }

    @Test fun relativeTimeLocalizesTimestampsAndRecognizedServerFallbacks() {
        val now = 40L * 86_400_000
        assertEquals("2 дня назад", Format.uploadTime(resources("ru"), now - 2 * 86_400_000, null, now))
        assertEquals("5 дней назад", Format.uploadTime(resources("ru"), null, "5 days ago", now))
        assertEquals("2 days ago", Format.uploadTime(resources("en"), null, "2 дня назад", now))
        assertEquals("Premiere", Format.uploadTime(resources("ru"), null, "Premiere", now))
    }
}

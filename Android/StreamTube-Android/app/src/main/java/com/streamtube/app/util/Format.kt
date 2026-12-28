package com.streamtube.app.util

import android.content.res.Resources
import android.icu.text.CompactDecimalFormat
import com.streamtube.app.R
import com.streamtube.app.data.innertube.J
import java.text.DecimalFormat
import java.util.Locale

object Format {
    private val compactFormats = ThreadLocal<Pair<Locale, CompactDecimalFormat>>()

    fun compact(res: Resources, n: Long): String {
        if (n < 0) return ""
        val locale = res.configuration.locales[0]
        if (n < 1000) return n.toString()
        val formatter = compactFormats.get()?.takeIf { it.first == locale }?.second
            ?: CompactDecimalFormat.getInstance(locale, CompactDecimalFormat.CompactStyle.SHORT).also {
                compactFormats.set(locale to it)
            }
        return formatter.format(n)
    }

    private fun compactQuantity(res: Resources, plural: Int, abbreviated: Int, n: Long): String = when {
        n < 0 -> ""
        n < 1000 -> quantity(res, plural, n, n.toString())
        // A rounded magnitude has its own grammar; 1001 isn't displayed as «1001 просмотр».
        else -> res.getString(abbreviated, compact(res, n))
    }

    private fun quantity(res: Resources, id: Int, n: Long, text: String): String {
        // Android takes an Int. For larger Long counts this preserves EN/RU endings, not every CLDR rule.
        val q = if (n <= Int.MAX_VALUE) n.toInt() else (100 + n % 100).toInt()
        return res.getQuantityString(id, q, text)
    }

    fun views(res: Resources, n: Long) = compactQuantity(res, R.plurals.meta_views, R.string.meta_views_compact, n)
    fun watching(res: Resources, n: Long) = if (n < 0) "" else res.getString(R.string.meta_watching, compact(res, n))
    fun subscribers(res: Resources, n: Long) = compactQuantity(res, R.plurals.meta_subscribers, R.string.meta_subscribers_compact, n)
    fun videos(res: Resources, n: Long) = if (n < 0) "" else quantity(res, R.plurals.meta_videos, n, n.toString())

    fun duration(totalSec: Long): String {
        if (totalSec <= 0) return ""
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    fun position(ms: Long): String = duration((ms / 1000).coerceAtLeast(0)).ifEmpty { "0:00" }

    fun uploadTime(res: Resources, epochMs: Long?, fallback: String?, now: Long = System.currentTimeMillis()): String? {
        val timestamp = epochMs?.takeIf { it > 0 }
        val age = J.relativeAge(fallback)
        // Items may derive the timestamp from the same label. Keep its precision while current,
        // but do not freeze a cached "12 days ago" label when that video is now months old.
        if (age != null && (timestamp == null || (timestamp <= now && (now - timestamp) / age.unit.millis == age.count))) {
            val id = when (age.unit) {
                J.AgeUnit.SECOND -> R.plurals.meta_second
                J.AgeUnit.MINUTE -> R.plurals.meta_minute
                J.AgeUnit.HOUR -> R.plurals.meta_hour
                J.AgeUnit.DAY -> R.plurals.meta_day
                J.AgeUnit.WEEK -> R.plurals.meta_week
                J.AgeUnit.MONTH -> R.plurals.meta_month
                J.AgeUnit.YEAR -> R.plurals.meta_year
            }
            return quantity(res, id, age.count, age.count.toString())
        }
        if (timestamp == null) return fallback
        if (timestamp > now) return res.getString(R.string.meta_upcoming)
        val diff = (now - timestamp) / 1000
        val (n, id) = when {
            diff < 60 -> return res.getString(R.string.meta_now)
            diff < 3600 -> diff / 60 to R.plurals.meta_minute
            diff < 86_400 -> diff / 3600 to R.plurals.meta_hour
            diff < 7 * 86_400 -> diff / 86_400 to R.plurals.meta_day
            diff < 30 * 86_400 -> diff / (7 * 86_400) to R.plurals.meta_week
            diff < 365 * 86_400 -> diff / (30 * 86_400) to R.plurals.meta_month
            else -> diff / (365 * 86_400) to R.plurals.meta_year
        }
        return quantity(res, id, n, n.toString())
    }

    fun bytes(n: Long): String {
        if (n <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        var v = n.toDouble()
        var i = 0
        while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
        return if (i == 0) "$n B" else DecimalFormat("0.0").format(v) + " " + units[i]
    }

    /** Joins the non-blank parts with a middle dot, as the meta line under a video title. */
    fun meta(vararg parts: String?): String = parts.filter { !it.isNullOrBlank() }.joinToString(" • ")
}

fun Format.speed(s: Float): String {
    val t = if (s == s.toInt().toFloat()) s.toInt().toString() else DecimalFormat("0.##").format(s)
    return "${t}x"
}

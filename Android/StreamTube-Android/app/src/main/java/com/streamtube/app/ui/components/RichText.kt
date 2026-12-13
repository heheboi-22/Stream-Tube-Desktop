package com.streamtube.app.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.fromHtml

private val urlRegex = Regex("""https?://[^\s<>"]+""")
private val timeRegex = Regex("""(?<![\d:])(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?![\d:])""")

/** Seconds of a "1:02:03" / "4:05" timestamp. */
fun parseTimestamp(text: String): Long? {
    val m = timeRegex.matchEntire(text.trim()) ?: return null
    val h = m.groupValues[1].toLongOrNull() ?: 0
    return h * 3600 + m.groupValues[2].toLong() * 60 + m.groupValues[3].toLong()
}

/**
 * Description and comment text with working links. Timestamps become "t:<seconds>" links
 * so the caller can seek; other links are passed through.
 */
@Composable
fun rememberRichText(text: String, isHtml: Boolean, onLink: (String) -> Unit): AnnotatedString {
    val color = MaterialTheme.colorScheme.secondary
    val latest by rememberUpdatedState(onLink)
    return remember(text, isHtml, color) {
        val styles = TextLinkStyles(SpanStyle(color = color))
        val listener = LinkInteractionListener { a ->
            when (a) {
                is LinkAnnotation.Url -> latest(a.url)
                is LinkAnnotation.Clickable -> latest(a.tag)
            }
        }
        if (isHtml) {
            val parsed = AnnotatedString.fromHtml(text.replace("\n", "<br>"), styles, listener)
            // Timestamps in HTML from YouTube are already links; plain ones in comments are not.
            linkifyTimes(parsed, styles, listener)
        } else {
            buildAnnotatedString {
                append(text)
                urlRegex.findAll(text).forEach { m ->
                    addLink(LinkAnnotation.Url(m.value, styles, listener), m.range.first, m.range.last + 1)
                }
                timeRegex.findAll(text).forEach { m ->
                    val secs = parseTimestamp(m.value) ?: return@forEach
                    addLink(LinkAnnotation.Clickable("t:$secs", styles, listener), m.range.first, m.range.last + 1)
                }
            }
        }
    }
}

private fun linkifyTimes(s: AnnotatedString, styles: TextLinkStyles, listener: LinkInteractionListener): AnnotatedString {
    val linked = s.getLinkAnnotations(0, s.length)
    val matches = timeRegex.findAll(s.text).filter { m -> linked.none { it.start <= m.range.first && it.end > m.range.first } }.toList()
    if (matches.isEmpty()) return s
    return buildAnnotatedString {
        append(s)
        matches.forEach { m ->
            val secs = parseTimestamp(m.value) ?: return@forEach
            addLink(LinkAnnotation.Clickable("t:$secs", styles, listener), m.range.first, m.range.last + 1)
        }
    }
}

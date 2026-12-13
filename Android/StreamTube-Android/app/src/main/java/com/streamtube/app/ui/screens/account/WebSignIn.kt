package com.streamtube.app.ui.screens.account

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.streamtube.app.data.account.AccountRepository
import com.streamtube.app.ui.LocalContainer
import kotlinx.coroutines.launch

/** Pages the sign-in may show. Everything else opens in the user's browser instead. */
internal fun isSignInHost(url: Uri?): Boolean {
    if (url == null || url.scheme != "https") return false
    val host = url.host?.lowercase() ?: return false
    return host == "accounts.google.com" || host == "myaccount.google.com" || host == "consent.google.com" ||
        Regex("""accounts\.google\.[a-z]{2,3}(\.[a-z]{2})?""").matches(host) ||
        host == "youtube.com" || host.endsWith(".youtube.com") || host == "accounts.youtube.com" ||
        host == "gds.google.com"
}

private const val SIGN_IN_URL = "https://accounts.google.com/ServiceLogin?service=youtube&uilel=3&passive=true" +
    "&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26app%3Ddesktop%26next%3Dhttps%253A%252F%252Fwww.youtube.com%252F"

private fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** Removes everything the sign-in page left in the app's WebView storage. */
internal fun wipeWebViewData(webView: WebView?) {
    CookieManager.getInstance().apply { removeAllCookies(null); flush() }
    WebStorage.getInstance().deleteAllData()
    webView?.apply { clearCache(true); clearHistory(); clearFormData() }
}

internal fun parseCookies(header: String?): Map<String, String> =
    header.orEmpty().split(';').mapNotNull { part ->
        val i = part.indexOf('=')
        if (i <= 0) null else part.substring(0, i).trim() to part.substring(i + 1).trim()
    }.toMap()

/**
 * Google's sign-in page in a WebView, for the browser session (comments). Once YouTube shows the
 * signed-in page, its cookies are handed to [AccountRepository.connectWeb] and the WebView's own
 * copy is deleted.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebSignInScreen(onDone: (String?) -> Unit) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableFloatStateOf(0f) }
    var host by remember { mutableStateOf("accounts.google.com") }
    var finishing by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    // Keep the password page out of screenshots and the recent-apps preview.
    DisposableEffect(Unit) {
        val window = context.activity()?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            wipeWebViewData(webView)
            webView?.destroy()
        }
    }
    BackHandler {
        val w = webView
        if (w != null && w.canGoBack() && !finishing) w.goBack() else onDone(null)
    }

    fun capture(view: WebView) {
        if (finishing) return
        val cookies = parseCookies(CookieManager.getInstance().getCookie("https://www.youtube.com"))
        if (!AccountRepository.hasLogin(cookies)) return
        finishing = true
        // The page's own session id, for brand accounts (as the desktop app reads it).
        view.evaluateJavascript(
            "(function(){try{return (window.ytcfg&&ytcfg.get('LOGGED_IN')===true)?(ytcfg.get('DELEGATED_SESSION_ID')||''):''}catch(e){return ''}})()",
        ) { raw ->
            val pageId = raw?.trim('"')?.takeIf { it.isNotEmpty() && it.length <= 32 && it.all(Char::isDigit) }
            scope.launch {
                val result = runCatching { c.account.connectWeb(cookies, pageId) }
                wipeWebViewData(view)
                onDone(result.fold({ "Connected as ${it.name}" }, { it.message ?: "Couldn't connect" }))
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onDone(null) }) { Icon(Icons.Filled.Close, "Cancel") }
            Column(Modifier.weight(1f)) {
                Text("Sign in to YouTube", style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Filled.Lock, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(host, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(12.dp))
        }
        AnimatedVisibility(progress in 0.01f..0.99f, enter = fadeIn(), exit = fadeOut()) {
            LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth())
        }
        Box(Modifier.fillMaxSize()) {
            AndroidView(
                factory = { ctx ->
                    wipeWebViewData(null)
                    WebView(ctx).apply {
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            allowFileAccess = false
                            allowContentAccess = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            setSupportMultipleWindows(false)
                            javaScriptCanOpenWindowsAutomatically = false
                            setGeolocationEnabled(false)
                            // Google turns embedded browsers away by their "wv" marker; the page is
                            // otherwise the same Chrome engine.
                            userAgentString = userAgentString.replace("; wv", "")
                        }
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                val url = request.url
                                if (isSignInHost(url)) return false
                                // Help links and the like: the user's own browser, never this page.
                                if (url.scheme == "https" || url.scheme == "http") {
                                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                }
                                return true
                            }

                            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                host = Uri.parse(url).host.orEmpty()
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                val h = Uri.parse(url).host.orEmpty()
                                if (h == "youtube.com" || h.endsWith(".youtube.com")) capture(view)
                            }
                        }
                        webChromeClient = object : android.webkit.WebChromeClient() {
                            override fun onProgressChanged(view: WebView, newProgress: Int) { progress = newProgress / 100f }
                        }
                        loadUrl(SIGN_IN_URL)
                        webView = this
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            if (finishing) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(16.dp))
                        Text("Connecting your account…", style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

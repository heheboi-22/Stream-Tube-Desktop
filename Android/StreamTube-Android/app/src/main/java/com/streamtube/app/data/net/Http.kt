package com.streamtube.app.data.net

import okhttp3.Cache
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Network options that can change while the app runs. Every client built by [Http] reads
 * them on each new connection, so a change in Settings applies to the next request.
 */
object NetworkOptions {
    @Volatile var ipv4Only: Boolean = false
    @Volatile var proxyType: String = "none" // none | http | socks
    @Volatile var proxyHost: String = ""
    @Volatile var proxyPort: Int = 0
}

private object SettingsDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val all = Dns.SYSTEM.lookup(hostname)
        if (!NetworkOptions.ipv4Only) return all
        val v4 = all.filterIsInstance<Inet4Address>()
        return v4.ifEmpty { all }
    }
}

private object SettingsProxySelector : ProxySelector() {
    override fun select(uri: URI?): List<Proxy> {
        val host = NetworkOptions.proxyHost
        val port = NetworkOptions.proxyPort
        if (host.isBlank() || port !in 1..65535) return listOf(Proxy.NO_PROXY)
        val type = when (NetworkOptions.proxyType) {
            "http" -> Proxy.Type.HTTP
            "socks" -> Proxy.Type.SOCKS
            else -> return listOf(Proxy.NO_PROXY)
        }
        return listOf(Proxy(type, InetSocketAddress.createUnresolved(host, port)))
    }

    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
}

object Http {
    const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

    @Volatile private var cacheDir: File? = null

    fun init(cacheDir: File) {
        this.cacheDir = cacheDir
    }

    /** Client for API calls (YouTube, SponsorBlock, DeArrow, RYD). */
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(SettingsDns)
            .proxySelector(SettingsProxySelector)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .apply { cacheDir?.let { cache(Cache(File(it, "http"), 32L * 1024 * 1024)) } }
            .build()
    }

    /** Client for media and downloads: same network options, longer timeouts, no cache. */
    val mediaClient: OkHttpClient by lazy {
        client.newBuilder()
            .cache(null)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}

package com.telegramstream

import com.lagradost.cloudstream3.app
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * All network access of the provider goes through here so that the user's
 * proxy / endpoint / web-proxy settings are applied in one place.
 */
object TelegramNet {
    const val UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0.0.0 Mobile Safari/537.36"

    /** Alternative domains that serve the same public web preview as t.me. */
    private val MIRRORS = listOf("https://telegram.me", "https://telegram.dog")

    @Volatile private var cachedClient: OkHttpClient? = null
    @Volatile private var cachedKey: String = ""

    // ------------------------------------------------------------------ HTTP client

    fun client(): OkHttpClient {
        val key = TelegramSettings.proxyKey()
        cachedClient?.let { if (key == cachedKey) return it }
        return synchronized(this) {
            cachedClient?.let { if (key == cachedKey) return@synchronized it }

            val builder = app.baseClient.newBuilder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(40, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)

            if (TelegramSettings.proxyActive) {
                val host = TelegramSettings.proxyHost
                val port = TelegramSettings.proxyPort
                val user = TelegramSettings.proxyUser
                val pass = TelegramSettings.proxyPass
                val socks = TelegramSettings.proxyType == TelegramSettings.PROXY_SOCKS5

                builder.proxy(Proxy(if (socks) Proxy.Type.SOCKS else Proxy.Type.HTTP, InetSocketAddress(host, port)))

                if (user.isNotBlank()) {
                    if (socks) {
                        installSocksAuth(host, port, user, pass)
                    } else {
                        builder.proxyAuthenticator { _, response ->
                            response.request.newBuilder()
                                .header("Proxy-Authorization", Credentials.basic(user, pass))
                                .build()
                        }
                    }
                }
            }

            val c = builder.build()
            cachedClient = c
            cachedKey = key
            c
        }
    }

    /**
     * Java has no per-socket SOCKS credentials, so an Authenticator is used. It only answers
     * for this exact proxy host:port and returns null (= not handled) for everything else.
     */
    private fun installSocksAuth(host: String, port: Int, user: String, pass: String) {
        Authenticator.setDefault(object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication? {
                return if (requestorType == RequestorType.PROXY &&
                    requestingPort == port &&
                    (requestingHost.equals(host, true) || requestingHost == null)
                ) PasswordAuthentication(user, pass.toCharArray()) else null
            }
        })
    }

    // ------------------------------------------------------------------ URL rewriting

    /** Passes [url] through the user's web-proxy template (if one is set). */
    fun applyWebProxy(url: String): String {
        val t = TelegramSettings.webProxyTemplate
        if (t.isBlank()) return url
        return if (t.contains("{url}")) t.replace("{url}", URLEncoder.encode(url, "UTF-8")) else t + url
    }

    /** Endpoint first, then mirror domains (only when no web-proxy template is in use). */
    private fun bases(): List<String> {
        val list = ArrayList<String>()
        list.add(TelegramSettings.endpoint)
        if (TelegramSettings.mirrorFallback && TelegramSettings.webProxyTemplate.isBlank()) {
            for (m in MIRRORS) if (m !in list) list.add(m)
        }
        return list
    }

    /**
     * URL to hand to the video player / image loader.
     * - web-proxy template is applied if set
     * - when a real proxy is active the URL is routed through the local forwarder, because the
     *   player itself cannot use an HTTP/SOCKS proxy (not possible while casting: the TV can't reach 127.0.0.1)
     */
    fun wrapMedia(url: String, isCasting: Boolean = false): String {
        val u = applyWebProxy(url)
        return if (TelegramSettings.proxyActive && !isCasting) LocalStreamProxy.urlFor(u) else u
    }

    fun wrapMediaOrNull(url: String?): String? = url?.let { wrapMedia(it) }

    // ------------------------------------------------------------------ fetching

    private fun getString(url: String, referer: String?): String {
        val rb = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept-Language", "en-US,en;q=0.9")
        if (referer != null) rb.header("Referer", referer)
        client().newCall(rb.build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            return r.body?.string() ?: throw IOException("Empty response")
        }
    }

    /**
     * Blocking GET of a Telegram path such as "/s/channel?before=12".
     * Tries the configured endpoint, then mirrors. Call from a background thread.
     */
    fun getDocument(path: String): Document {
        var last: Exception? = null
        for (base in bases()) {
            try {
                val html = getString(applyWebProxy(base + path), base + "/")
                val doc = Jsoup.parse(html, base + "/")
                // A block page / captive portal has no Telegram markup at all -> try the next mirror
                if (doc.selectFirst("[class*=tgme]") == null) throw IOException("Not a Telegram page")
                return doc
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IOException("No endpoint available")
    }

    /** Used by the "Save & Test" button in settings. */
    fun testConnection(): String {
        val t0 = System.currentTimeMillis()
        return try {
            val doc = getDocument("/s/telegram")
            val posts = doc.select(".tgme_widget_message_wrap").size
            "OK - reached Telegram in ${System.currentTimeMillis() - t0} ms ($posts posts read)"
        } catch (e: Exception) {
            "Failed: ${e.message ?: e.javaClass.simpleName}"
        }
    }
}

package com.telegramstream

import android.content.Context
import android.content.SharedPreferences

/**
 * All user-configurable options of the Telegram provider.
 * Stored in SharedPreferences, edited from the plugin's Settings screen (TelegramSettingsDialog).
 */
object TelegramSettings {
    private const val PREFS = "telegram_provider_settings"
    const val DEFAULT_ENDPOINT = "https://t.me"

    const val PROXY_HTTP = "HTTP"
    const val PROXY_SOCKS5 = "SOCKS5"

    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        val appCtx = context.applicationContext ?: context
        prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    private fun str(key: String, def: String = ""): String = prefs?.getString(key, def) ?: def
    private fun bool(key: String, def: Boolean): Boolean = prefs?.getBoolean(key, def) ?: def
    private fun int(key: String, def: Int): Int = prefs?.getInt(key, def) ?: def

    // ------------------------------------------------------------------ channels

    /** Raw text typed by the user (comma / space / newline separated). */
    var channelsRaw: String
        get() = str("channels")
        set(v) { prefs?.edit()?.putString("channels", v)?.apply() }

    private val channelNameRegex = Regex("""^[A-Za-z0-9_]{4,}$""")

    /** Cleaned list of channel usernames. Accepts "@name", "name", "t.me/name", "https://t.me/s/name". */
    val channelList: List<String>
        get() = channelsRaw
            .split(',', ';', '\n', ' ', '\t')
            .map {
                it.trim()
                    .removePrefix("https://").removePrefix("http://")
                    .removePrefix("t.me/s/").removePrefix("t.me/")
                    .removePrefix("telegram.me/").removePrefix("telegram.dog/")
                    .removePrefix("@")
                    .substringBefore('/').substringBefore('?')
            }
            .filter { channelNameRegex.matches(it) }
            .distinct()

    // ------------------------------------------------------------------ endpoint / "Telegram API"

    /** Base URL used instead of https://t.me (a mirror, your own gateway, a Cloudflare Worker ...). */
    var endpointRaw: String
        get() = str("endpoint", DEFAULT_ENDPOINT)
        set(v) { prefs?.edit()?.putString("endpoint", v.trim())?.apply() }

    val endpoint: String
        get() {
            var e = endpointRaw.trim().trimEnd('/')
            if (e.isBlank()) return DEFAULT_ENDPOINT
            if (!e.startsWith("http://") && !e.startsWith("https://")) e = "https://$e"
            return e
        }

    /**
     * Optional "web proxy" template for blocked networks. Every page and video URL is passed through it.
     *   https://my-worker.workers.dev/?url={url}    ->  {url} is replaced by the URL-encoded target
     *   https://my-proxy.example.com/               ->  the target URL is simply appended
     */
    var webProxyTemplate: String
        get() = str("web_proxy_template")
        set(v) { prefs?.edit()?.putString("web_proxy_template", v.trim())?.apply() }

    /** When t.me is blocked, also try telegram.me and telegram.dog automatically. */
    var mirrorFallback: Boolean
        get() = bool("mirror_fallback", true)
        set(v) { prefs?.edit()?.putBoolean("mirror_fallback", v)?.apply() }

    // ------------------------------------------------------------------ proxy

    var proxyEnabled: Boolean
        get() = bool("proxy_enabled", false)
        set(v) { prefs?.edit()?.putBoolean("proxy_enabled", v)?.apply() }

    var proxyType: String
        get() = str("proxy_type", PROXY_HTTP)
        set(v) { prefs?.edit()?.putString("proxy_type", v)?.apply() }

    var proxyHost: String
        get() = str("proxy_host")
        set(v) { prefs?.edit()?.putString("proxy_host", v.trim())?.apply() }

    var proxyPort: Int
        get() = int("proxy_port", 0)
        set(v) { prefs?.edit()?.putInt("proxy_port", v)?.apply() }

    var proxyUser: String
        get() = str("proxy_user")
        set(v) { prefs?.edit()?.putString("proxy_user", v)?.apply() }

    var proxyPass: String
        get() = str("proxy_pass")
        set(v) { prefs?.edit()?.putString("proxy_pass", v)?.apply() }

    /** True only when the proxy switch is on AND host/port are filled in. */
    val proxyActive: Boolean
        get() = proxyEnabled && proxyHost.isNotBlank() && proxyPort in 1..65535

    /** Changes whenever a proxy-related setting changes (used to rebuild the HTTP client). */
    fun proxyKey(): String =
        "$proxyActive|$proxyType|$proxyHost|$proxyPort|$proxyUser|$proxyPass"
}

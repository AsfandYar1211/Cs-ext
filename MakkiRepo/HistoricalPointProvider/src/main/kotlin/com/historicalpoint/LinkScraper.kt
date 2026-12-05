package com.historicalpoint

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.getAndUnpack
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlin.coroutines.cancellation.CancellationException

/**
 * Finds the video of an episode page, in this order:
 *  1. every video-host URL in the RAW html (iframes, links, data-attributes, scripts)
 *     -> CloudStream's built-in extractors
 *  2. host specific helpers (vidara.to)
 *  3. generic "open the player page and look inside" (packed JS, base64, nested iframes, /e/<id>)
 *  4. last resort: load the player in a hidden WebView and capture the real .m3u8 / .mp4 request
 * Several working sources are returned as "<label> 1 - ...", "<label> 2 - ...".
 */
object LinkScraper {

    private val urlRegex = Regex(
        """(?:https?:)?//[A-Za-z0-9][A-Za-z0-9.\-]*\.[A-Za-z]{2,}(?::\d+)?(?:/[^\s"'<>\\^`{|}]*)?"""
    )

    private val skipExt = Regex(
        """\.(?:js|css|png|jpe?g|gif|svg|webp|avif|bmp|ico|woff2?|ttf|otf|eot|xml|json|txt|map)(?:\?.*)?$""",
        RegexOption.IGNORE_CASE
    )

    private val skipHosts = listOf(
        "google-analytics.com", "googletagmanager.com", "googleapis.com", "gstatic.com",
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "www.google.com", "play.google.com", "accounts.google.com", "maps.google.com",
        "support.google.com", "withgoogle.com",
        "facebook.com", "facebook.net", "fb.me", "instagram.com", "twitter.com", "x.com",
        "t.me", "telegram.me", "whatsapp.com", "wa.me", "pinterest.com", "linkedin.com",
        "wikipedia.org", "w.org", "wordpress.org", "wp.com", "gravatar.com", "schema.org",
        "w3.org", "jsdelivr.net", "cdnjs.cloudflare.com", "unpkg.com", "fontawesome.com",
        "elementor.com", "generatepress.com", "flatsome.com", "apple.com", "paypal.com",
        "cloudflare.com", "monetag.com", "adsterra.com", "a-ads.com", "tielabs.com",
        "trt1.com.tr", "dizitakvimi.com", "habercitv.com.tr"
    )

    /** URLs that look like a player / embed page (used to decide where to dig deeper) */
    private val playerHint = Regex(
        """(?i)(/embed|/e/|/v/|/f/|/d/|/w/|/play|/watch|/stream|/video|player|iframe|\.html?(?:\?.*)?$|^https?://[^/]+/[A-Za-z0-9_-]{6,40}/?(?:\?.*)?$)"""
    )

    private val mediaRegex = Regex(
        """https?://[^\s"'<>\\]+?\.(?:m3u8|mp4)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE
    )

    private val shortIdRegex = Regex("""^(https?://[^/]+)/([A-Za-z0-9_-]{6,40})/?$""")

    private fun hostMatches(host: String, list: List<String>) =
        list.any { host == it || host.endsWith(".$it") }

    private fun hostOf(url: String) =
        runCatching { java.net.URI(url).host }.getOrNull()?.lowercase().orEmpty()

    /** Returns video-host candidates in the order they appear on the page. */
    fun extract(html: String, ownHosts: List<String>): List<String> {
        val text = html
            .replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("&amp;", "&")
            .replace("&#038;", "&")

        val out = LinkedHashMap<String, String>()
        for (m in urlRegex.findAll(text)) {
            var u = m.value.trimEnd('.', ',', ')', ';', ']')
            if (u.startsWith("//")) u = "https:$u"

            val uri = runCatching { java.net.URI(u) }.getOrNull() ?: continue
            val host = uri.host?.lowercase() ?: continue
            if (hostMatches(host, ownHosts) || hostMatches(host, skipHosts)) continue
            if (skipExt.containsMatchIn(u)) continue

            // bare homepages / profile links are not videos
            val path = uri.path ?: ""
            if (path.length <= 1 && uri.query.isNullOrBlank()) continue

            // YouTube: only real embeds / watch links, never the muted looping trailer
            if (host.contains("youtube") || host == "youtu.be") {
                if (u.contains("mute=1")) continue
                if (!u.contains("/embed/") && !u.contains("watch?v=") && host != "youtu.be") continue
            }

            val key = u.substringAfter("://").trimEnd('/').lowercase()
            out.putIfAbsent(key, u)
        }
        return out.values.toList()
    }

    private fun directType(url: String): ExtractorLinkType? {
        val p = url.substringBefore("?").lowercase()
        return when {
            p.endsWith(".m3u8") -> ExtractorLinkType.M3U8
            p.endsWith(".mp4") || p.endsWith(".mkv") || p.endsWith(".webm") -> ExtractorLinkType.VIDEO
            else -> null
        }
    }

    // ------------------------------------------------------------------ host specific

    /** vidara.to/e/<code> -> POST /api/stream {filecode} -> streaming_url (m3u8) */
    private suspend fun vidaraApi(embedUrl: String): List<ExtractorLink> {
        val code = embedUrl.substringAfterLast("/").substringBefore("?")
        if (code.isBlank()) return emptyList()
        val text = app.post(
            "https://vidara.to/api/stream",
            json = mapOf(
                "filecode" to code,
                "device" to "desktop",
                "codecs" to listOf("h264", "h265", "av1")
            ),
            referer = embedUrl
        ).text
        val stream = org.json.JSONObject(text).optString("streaming_url")
        if (!stream.startsWith("http")) return emptyList()
        return listOf(
            newExtractorLink("Vidara", "Vidara", stream, ExtractorLinkType.M3U8) {
                this.referer = embedUrl
                this.quality = Qualities.Unknown.value
            }
        )
    }

    // ------------------------------------------------------------------ generic page scan

    private suspend fun mediaLink(label: String, media: String, referer: String): ExtractorLink =
        newExtractorLink(label, label, media, directType(media) ?: ExtractorLinkType.VIDEO) {
            this.referer = referer
            this.quality = Qualities.Unknown.value
        }

    /** Opens one embed page and searches it (and what it unpacks / decodes / nests) for media. */
    private suspend fun scan(
        url: String,
        pageUrl: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit
    ): List<ExtractorLink> {
        val body = runCatching { app.get(url, referer = pageUrl).text }.getOrNull() ?: return emptyList()

        val unpacked = if (body.contains("eval(function(p,a,c,k,e,d)")) {
            runCatching { getAndUnpack(body) }.getOrNull()
        } else null

        val decoded = Regex("""atob\(\s*["']([A-Za-z0-9+/=]{16,})["']\s*\)""")
            .findAll(body)
            .mapNotNull {
                runCatching {
                    String(android.util.Base64.decode(it.groupValues[1], android.util.Base64.DEFAULT))
                }.getOrNull()
            }
            .joinToString("\n")

        val text = ((unpacked ?: "") + "\n" + decoded + "\n" + body)
            .replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")

        val out = ArrayList<ExtractorLink>()
        for (m in mediaRegex.findAll(text).map { it.value }.distinct()) {
            out.add(mediaLink(label, m, url))
        }
        if (out.isNotEmpty()) return out

        // nothing direct: the embed page may itself contain another player
        val iframeRegex = Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        for (m in iframeRegex.findAll(body).take(4)) {
            val inner = runCatching { java.net.URI(url).resolve(m.groupValues[1]).toString() }.getOrNull()
                ?: continue
            if (!inner.startsWith("http")) continue
            runCatching { loadExtractor(inner, url, subtitleCallback) { out.add(it) } }
                .onFailure { if (it is CancellationException) throw it }
            if (out.isEmpty()) {
                // also scan the inner page one level deep
                val deeper = runCatching { app.get(inner, referer = url).text }.getOrNull().orEmpty()
                    .replace("\\/", "/")
                for (mm in mediaRegex.findAll(deeper).map { it.value }.distinct()) {
                    out.add(mediaLink(label, mm, inner))
                }
            }
            if (out.isNotEmpty()) break
        }
        return out
    }

    private suspend fun fallback(
        url: String,
        pageUrl: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit
    ): List<ExtractorLink> {
        val variants = LinkedHashSet<String>()
        variants.add(url)
        // many "StreamWish / Filemoon" style hosts only serve the player on /e/<id>
        shortIdRegex.find(url.substringBefore("?"))?.let {
            variants.add("${it.groupValues[1]}/e/${it.groupValues[2]}")
        }
        for (v in variants) {
            val got = scan(v, pageUrl, label, subtitleCallback)
            if (got.isNotEmpty()) return got
        }
        return emptyList()
    }

    /** Last resort: run the player page in a hidden WebView and capture the real media request. */
    private suspend fun webView(url: String, pageUrl: String, label: String): List<ExtractorLink> {
        val resolver = WebViewResolver(
            interceptUrl = Regex("""(?i)\.(m3u8|mp4)(?:[?#]|$)"""),
            script = """
                (function () {
                  var sel = ['.jw-icon-display', '.vjs-big-play-button', '.plyr__control--overlaid',
                             '.play-button', '#play', 'button[aria-label=Play]', '.fp-play', 'video'];
                  sel.forEach(function (q) {
                    var e = document.querySelector(q);
                    if (e) { try { e.click(); } catch (x) {} }
                  });
                })();
            """.trimIndent(),
            useOkhttp = false,
            timeout = 25_000L
        )
        val resolved = app.get(url, referer = pageUrl, interceptor = resolver).url
        if (resolved == url) return emptyList()
        if (!resolved.contains(".m3u8") && !resolved.contains(".mp4")) return emptyList()
        return listOf(mediaLink(label, resolved, url))
    }

    // ------------------------------------------------------------------ public entry

    /**
     * @param label used to number multiple sources, e.g. "Server 1 - Vidmoly", "Server 2 - Ok.ru"
     */
    suspend fun resolve(
        pageUrl: String,
        html: String,
        ownHosts: List<String>,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val groups = ArrayList<List<ExtractorLink>>()
        val candidates = extract(html, ownHosts)
        val unresolved = ArrayList<String>()

        for (candidate in candidates) {
            val got = ArrayList<ExtractorLink>()
            try {
                val direct = directType(candidate)
                if (direct != null) {
                    got.add(mediaLink(label, candidate, pageUrl))
                } else {
                    // 1) CloudStream's built-in extractors (a failure must not skip the fallbacks)
                    runCatching { loadExtractor(candidate, pageUrl, subtitleCallback) { got.add(it) } }
                        .onFailure { if (it is CancellationException) throw it }

                    // 2) + 3) fallbacks for hosts the built-in extractors could not handle
                    if (got.isEmpty()) {
                        val host = hostOf(candidate)
                        if (host == "vidara.to" || host.endsWith(".vidara.to")) {
                            runCatching { got.addAll(vidaraApi(candidate)) }
                                .onFailure { if (it is CancellationException) throw it }
                        }
                        if (got.isEmpty() && playerHint.containsMatchIn(candidate)) {
                            runCatching { got.addAll(fallback(candidate, pageUrl, label, subtitleCallback)) }
                                .onFailure { if (it is CancellationException) throw it }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // one broken host must not stop the others
            }
            if (got.isNotEmpty()) groups.add(got) else if (playerHint.containsMatchIn(candidate)) unresolved.add(candidate)
        }

        // 4) nothing worked at all -> let a real (hidden) browser find the stream
        if (groups.isEmpty()) {
            for (candidate in unresolved.take(3)) {
                val got = try {
                    webView(candidate, pageUrl, label)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
                if (got.isNotEmpty()) {
                    groups.add(got)
                    break
                }
            }
        }

        val numbered = groups.size > 1
        groups.forEachIndexed { index, links ->
            for (link in links) {
                if (!numbered) {
                    callback(link)
                } else {
                    callback(
                        newExtractorLink(
                            link.source,
                            "$label ${index + 1} - ${link.name}",
                            link.url,
                            link.type
                        ) {
                            this.referer = link.referer
                            this.quality = link.quality
                            this.headers = link.headers
                            this.extractorData = link.extractorData
                        }
                    )
                }
            }
        }
        return groups.isNotEmpty()
    }
}

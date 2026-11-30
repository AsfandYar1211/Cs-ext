package com.historicalpoint

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.getAndUnpack
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlin.coroutines.cancellation.CancellationException

/**
 * Scans the RAW html of an episode page (iframes, data-attributes, inline scripts, plain links)
 * for video-host URLs and resolves each one with CloudStream's extractors.
 * Direct .m3u8 / .mp4 links are emitted as-is.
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
        "cloudflare.com", "monetag.com", "adsterra.com", "a-ads.com", "tielabs.com"
    )

    private fun hostMatches(host: String, list: List<String>) =
        list.any { host == it || host.endsWith(".$it") }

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


    private val mediaRegex = Regex(
        """https?://[^\s"'<>\\]+?\.(?:m3u8|mp4)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE
    )

    private val playerHint = Regex("""(?i)(embed|/e/|/v/|/d/|/w/|player|iframe|\.html?$)""")

    /**
     * Last resort for hosts CloudStream has no extractor for:
     * open the embed page, unpack packed javascript, and look for direct .m3u8 / .mp4 URLs.
     */
    private suspend fun fallback(
        url: String,
        pageUrl: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit
    ): List<ExtractorLink> {
        val body = app.get(url, referer = pageUrl).text
        val unpacked = if (body.contains("eval(function(p,a,c,k,e,d)")) {
            runCatching { getAndUnpack(body) }.getOrNull()
        } else null
        val text = ((unpacked ?: "") + "\n" + body).replace("\\/", "/")

        val found = mediaRegex.findAll(text).map { it.value }.distinct().toList()
        val out = ArrayList<ExtractorLink>()
        for (u in found) {
            out.add(
                newExtractorLink(label, label, u, directType(u) ?: ExtractorLinkType.VIDEO) {
                    this.referer = url
                    this.quality = Qualities.Unknown.value
                }
            )
        }

        // nothing direct? the embed page may itself contain another player (iframe)
        if (out.isEmpty()) {
            val iframeRegex = Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            for (m in iframeRegex.findAll(body).take(4)) {
                val inner = runCatching { java.net.URI(url).resolve(m.groupValues[1]).toString() }.getOrNull()
                    ?: continue
                if (!inner.startsWith("http")) continue
                runCatching { loadExtractor(inner, url, subtitleCallback) { out.add(it) } }
                    .onFailure { if (it is CancellationException) throw it }
                if (out.isNotEmpty()) break
            }
        }
        return out
    }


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

    /**
     * @param label used to number multiple sources, e.g. "Part 1 - Vidmoly", "Part 2 - Ok.ru"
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

        for (candidate in extract(html, ownHosts)) {
            val got = ArrayList<ExtractorLink>()
            try {
                val direct = directType(candidate)
                if (direct != null) {
                    got.add(
                        newExtractorLink(label, label, candidate, direct) {
                            this.referer = pageUrl
                            this.quality = Qualities.Unknown.value
                        }
                    )
                } else {
                    // 1) CloudStream's built-in extractors (a failure here must not skip the fallbacks)
                    runCatching { loadExtractor(candidate, pageUrl, subtitleCallback) { got.add(it) } }
                        .onFailure { if (it is CancellationException) throw it }

                    // 2) fallbacks for hosts the built-in extractors could not handle
                    if (got.isEmpty()) {
                        val host = runCatching { java.net.URI(candidate).host }.getOrNull()
                            ?.lowercase().orEmpty()
                        if (host == "vidara.to" || host.endsWith(".vidara.to")) {
                            got.addAll(vidaraApi(candidate))
                        } else if (playerHint.containsMatchIn(candidate)) {
                            got.addAll(fallback(candidate, pageUrl, label, subtitleCallback))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // one broken host must not stop the others
            }
            if (got.isNotEmpty()) groups.add(got)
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

package com.telegramstream

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Streams videos posted in PUBLIC Telegram channels, using Telegram's own public web preview:
 *   https://t.me/s/<channel>                 list of recent posts
 *   https://t.me/s/<channel>?before=<id>     older posts
 *   https://t.me/s/<channel>?q=<text>        search inside a channel
 *   https://t.me/<channel>/<id>?embed=1      a single post (contains the <video src="...">)
 *
 * Settings (gear icon in CloudStream's extension list) control the channel list, the endpoint /
 * mirror / web-proxy used instead of t.me, and an HTTP/SOCKS5 proxy for pages, posters and video.
 *
 * Limits (these come from Telegram, not from this code):
 *  - only PUBLIC channels work (no private channels / groups, no invite links)
 *  - Telegram only exposes a playable <video> URL for some posts; posts that are sent as
 *    big "files/documents" are not streamable through the web preview.
 */
class TelegramProvider : MainAPI() {
    override var mainUrl = "https://t.me"
    override var name = "Telegram"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie)

    /** Channel usernames come from the plugin's Settings screen. */
    private val channels: List<String> get() = TelegramSettings.channelList

    override val mainPage: List<MainPageData>
        get() {
            val list = channels
            return if (list.isEmpty()) mainPageOf("none" to "Telegram: add channels in extension settings or search @channelname")
            else mainPageOf(*list.map { it to "@$it" }.toTypedArray())
        }

    // ------------------------------------------------------------------ model / parsing

    private data class Post(
        val channel: String,
        val id: Int,
        val title: String,
        val poster: String?,
        val videoSrc: String?
    ) {
        val url get() = "https://t.me/$channel/$id"
    }

    private data class Page(val posts: List<Post>, val minId: Int?)

    private val bgRegex = Regex("""url\(['"]?([^'")]+)['"]?\)""")
    private val channelRegex =
        Regex("""^(?:https?://)?(?:t\.me/(?:s/)?|@)([A-Za-z0-9_]{4,})\s*(.*)$""")
    private val postRegex = Regex("""t\.me/(?:s/)?([A-Za-z0-9_]+)/(\d+)""")

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    private fun parseMessages(doc: Document): Page {
        var minId: Int? = null
        val posts = ArrayList<Post>()

        for (wrap in doc.select(".tgme_widget_message_wrap")) {
            val msg = wrap.selectFirst(".tgme_widget_message") ?: continue
            val dataPost = msg.attr("data-post")
            if (!dataPost.contains("/")) continue
            val channel = dataPost.substringBefore("/")
            val id = dataPost.substringAfter("/").toIntOrNull() ?: continue
            minId = if (minId == null || id < minId) id else minId

            val player = wrap.selectFirst(
                ".tgme_widget_message_video_player, .tgme_widget_message_roundvideo_player"
            )
            val video = wrap.selectFirst("video")
            if (player == null && video == null) continue   // not a video post

            val caption = wrap.selectFirst(".tgme_widget_message_text")?.text()?.trim().orEmpty()
            val title = caption.ifBlank { "Video $id" }.let { if (it.length > 90) it.take(90) + "…" else it }

            val thumb = wrap.selectFirst(".tgme_widget_message_video_thumb, .tgme_widget_message_roundvideo_thumb")
                ?.attr("style")?.let { bgRegex.find(it)?.groupValues?.get(1) }
                ?: video?.attr("poster")?.takeIf { it.isNotBlank() }

            val src = video?.attr("src")?.takeIf { it.isNotBlank() }
                ?: video?.selectFirst("source")?.attr("src")?.takeIf { it.isNotBlank() }

            posts.add(Post(channel, id, title, fixUrlNull(thumb), fixUrlNull(src)))
        }
        return Page(posts, minId)
    }

    private suspend fun fetchChannel(channel: String, before: Int? = null, query: String? = null): Page {
        val params = ArrayList<String>()
        if (before != null) params.add("before=$before")
        if (!query.isNullOrBlank()) params.add("q=${enc(query)}")
        val path = "/s/$channel" + if (params.isEmpty()) "" else "?" + params.joinToString("&")
        return parseMessages(fetchDoc(path))
    }

    /** All page loads go through TelegramNet (proxy / mirrors / web-proxy aware). */
    private suspend fun fetchDoc(path: String): Document =
        withContext(Dispatchers.IO) { TelegramNet.getDocument(path) }

    private fun Post.toSearch(): SearchResponse =
        newMovieSearchResponse(title, url, TvType.Movie) { this.posterUrl = TelegramNet.wrapMediaOrNull(poster) }

    // ------------------------------------------------------------------ main page

    /** (channel#page) -> id to pass as ?before= for the next page */
    private val cursors = ConcurrentHashMap<String, Int>()

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val empty = newHomePageResponse(request.name, emptyList<SearchResponse>(), hasNext = false)
        if (request.data == "none") return empty

        val channel = request.data
        val before: Int? = if (page <= 1) null else (cursors["$channel#${page - 1}"] ?: return empty)

        // no runCatching here: if the proxy/endpoint is wrong, CloudStream shows the error instead of an empty row
        val result = fetchChannel(channel, before)
        result.minId?.let { cursors["$channel#$page"] = it }

        val items = result.posts.reversed().map { it.toSearch() }   // newest first
        val hasNext = result.minId != null && result.minId > 1
        return newHomePageResponse(request.name, items, hasNext = hasNext)
    }

    // ------------------------------------------------------------------ search

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()

        // "@channel", "t.me/channel", or "@channel some words"  -> browse / search that channel
        val m = channelRegex.find(q)
        if (m != null) {
            val channel = m.groupValues[1]
            val words = m.groupValues[2].trim().ifBlank { null }
            return runCatching { fetchChannel(channel, null, words) }.getOrNull()
                ?.posts?.reversed()?.map { it.toSearch() } ?: emptyList()
        }

        // plain words -> search inside every configured channel
        return channels
            .amap { ch -> runCatching { fetchChannel(ch, null, q).posts }.getOrDefault(emptyList()) }
            .flatten()
            .reversed()
            .map { it.toSearch() }
    }

    // ------------------------------------------------------------------ details / links

    /** Finds one post (title, poster, direct video url). */
    private suspend fun findPost(channel: String, id: Int): Post? {
        // 1) the single-post embed page
        val embed = runCatching {
            parseMessages(fetchDoc("/$channel/$id?embed=1&mode=tme")).posts
                .firstOrNull { it.id == id }
        }.getOrNull()
        if (embed != null && embed.videoSrc != null) return embed

        // 2) the channel preview page that ends at this post
        val viaList = runCatching {
            fetchChannel(channel, before = id + 1).posts.firstOrNull { it.id == id }
        }.getOrNull()
        return viaList ?: embed
    }

    private fun parseTarget(url: String): Pair<String, Int>? {
        val m = postRegex.find(url) ?: return null
        val id = m.groupValues[2].toIntOrNull() ?: return null
        return m.groupValues[1] to id
    }

    override suspend fun load(url: String): LoadResponse? {
        val (channel, id) = parseTarget(url) ?: return null
        val post = findPost(channel, id)
        val title = post?.title ?: "Video $id"
        val link = "https://t.me/$channel/$id"
        return newMovieLoadResponse(title, link, TvType.Movie, link) {
            this.posterUrl = TelegramNet.wrapMediaOrNull(post?.poster)
            this.plot = "From Telegram channel @$channel"
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val (channel, id) = parseTarget(data) ?: return false
        val src = findPost(channel, id)?.videoSrc ?: return false

        // Applies web-proxy template and/or the local forwarder so playback also works where Telegram CDN is blocked
        val finalUrl = TelegramNet.wrapMedia(src, isCasting)

        callback(
            newExtractorLink(name, "Telegram @$channel", finalUrl, ExtractorLinkType.VIDEO) {
                this.referer = "https://t.me/"
                this.quality = Qualities.Unknown.value
            }
        )
        return true
    }
}

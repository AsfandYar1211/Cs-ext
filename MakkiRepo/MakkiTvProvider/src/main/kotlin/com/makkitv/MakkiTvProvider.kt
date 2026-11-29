package com.makkitv

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class MakkiTvProvider : MainAPI() {
    override var mainUrl = "https://makkitv.com"
    override var name = "MakkiTV"
    override var lang = "ur"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.TvSeries)

    override val mainPage = mainPageOf(
        "$mainUrl/" to "Series",
        "$mainUrl/#latest" to "Latest Episodes",
    )

    // ---------- helpers ----------

    private val episodeRegex = Regex("""episode-(\d+)""", RegexOption.IGNORE_CASE)
    private val seasonRegex = Regex("""season-(\d+)""", RegexOption.IGNORE_CASE)

    private val skipPathParts = listOf(
        "/category/", "/author/", "/tag/", "/wp-", "/page/", "/feed", "/privacy", "/contact", "/about"
    )

    private fun isEpisodeUrl(url: String) = episodeRegex.containsMatchIn(url)

    private fun isInternalContentUrl(url: String): Boolean {
        val u = url.substringBefore("#").trimEnd('/')
        if (!u.startsWith(mainUrl)) return false
        if (u == mainUrl) return false
        return skipPathParts.none { u.contains(it) }
    }

    /** "Kurulus Osman Season 6 In Urdu Subtitles By Makkitv" -> "Kurulus Osman Season 6" */
    private fun cleanTitle(raw: String): String {
        return raw
            .replace(Regex("""\s*[-–|:]?\s*(with|in)?\s*urdu\s*sub(title)?s?.*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*by\s*makki\s*tv.*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^watch\s+""", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifBlank { raw.trim() }
    }

    private fun slugToTitle(url: String): String {
        return url.trimEnd('/').substringAfterLast('/')
            .replace('-', ' ')
            .split(' ')
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
    }

    private fun Element.imgUrl(): String? {
        val img = selectFirst("img") ?: return null
        val src = listOf("data-lazy-src", "data-src", "src")
            .map { img.attr(it) }
            .firstOrNull { it.isNotBlank() && !it.startsWith("data:") }
        return fixUrlNull(src)
    }

    private fun toSearchResponse(url: String, title: String, poster: String?): SearchResponse {
        return newTvSeriesSearchResponse(cleanTitle(title), url, TvType.TvSeries) {
            this.posterUrl = poster
        }
    }

    // ---------- main page ----------

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // Homepage is a single page; no pagination.
        if (page > 1) return newHomePageResponse(request.name, emptyList<SearchResponse>(), hasNext = false)

        val doc = app.get(mainUrl).document

        val items: List<SearchResponse> = if (request.data.endsWith("#latest")) {
            // "Recent Posts" links -> single episodes
            doc.select("a[href]")
                .mapNotNull { a ->
                    val href = fixUrl(a.attr("href"))
                    if (!isInternalContentUrl(href) || !isEpisodeUrl(href)) return@mapNotNull null
                    val title = a.text().ifBlank { slugToTitle(href) }
                    toSearchResponse(href, title, null)
                }
                .distinctBy { it.url }
        } else {
            // Banner cards linking to series pages
            doc.select("a[href]:has(img)")
                .mapNotNull { a ->
                    val href = fixUrl(a.attr("href"))
                    if (!isInternalContentUrl(href) || isEpisodeUrl(href)) return@mapNotNull null
                    val title = a.selectFirst("img")?.attr("alt").takeUnless { it.isNullOrBlank() }
                        ?: slugToTitle(href)
                    toSearchResponse(href, title, a.imgUrl())
                }
                .distinctBy { it.url }
        }

        return newHomePageResponse(request.name, items, hasNext = false)
    }

    // ---------- search ----------

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = app.get("$mainUrl/?s=${query.encodeUri()}").document
        return doc.select("article").mapNotNull { art ->
            val a = art.selectFirst("h2 a, h1 a, .entry-title a") ?: return@mapNotNull null
            val href = fixUrl(a.attr("href"))
            if (!isInternalContentUrl(href)) return@mapNotNull null
            toSearchResponse(href, a.text(), art.imgUrl())
        }.distinctBy { it.url }
    }

    private fun String.encodeUri(): String = java.net.URLEncoder.encode(this, "UTF-8")

    // ---------- details ----------

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url).document
        val title = cleanTitle(
            doc.selectFirst("h1")?.text()
                ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
                ?: slugToTitle(url)
        )
        val poster = fixUrlNull(doc.selectFirst("meta[property=og:image]")?.attr("content"))
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")

        // A direct episode page -> expose it as a one-episode show so it is playable.
        if (isEpisodeUrl(url)) {
            val ep = newEpisode(url) {
                this.name = doc.selectFirst("h1")?.text()
                this.season = seasonRegex.find(url)?.groupValues?.get(1)?.toIntOrNull()
                this.episode = episodeRegex.find(url)?.groupValues?.get(1)?.toIntOrNull()
                this.posterUrl = poster
            }
            return newTvSeriesLoadResponse(title, url, TvType.TvSeries, listOf(ep)) {
                this.posterUrl = poster
                this.plot = plot
            }
        }

        val urlSeason = seasonRegex.find(url)?.groupValues?.get(1)?.toIntOrNull()
        val scope: Element = doc.selectFirst(".entry-content") ?: doc.body()

        val episodes = scope.select("a[href]")
            .mapNotNull { a ->
                val href = fixUrl(a.attr("href"))
                if (!isInternalContentUrl(href) || !isEpisodeUrl(href)) return@mapNotNull null
                val epNum = episodeRegex.find(href)?.groupValues?.get(1)?.toIntOrNull()
                val season = seasonRegex.find(href)?.groupValues?.get(1)?.toIntOrNull() ?: urlSeason
                newEpisode(href) {
                    this.name = a.text().ifBlank { "Episode $epNum" }
                    this.season = season
                    this.episode = epNum
                }
            }
            .distinctBy { it.data }
            .sortedWith(compareBy<Episode>({ it.season ?: 0 }, { it.episode ?: 0 }))

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.plot = plot
        }
    }

    // ---------- links ----------

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // Scan the raw page for video hosts (e.g. https://bestwish.lol/<id>) and resolve them.
        val html = app.get(data, referer = mainUrl).text
        return LinkScraper.resolve(
            pageUrl = data,
            html = html,
            ownHosts = listOf("makkitv.com", "makkitv.studio"),
            label = "Link",
            subtitleCallback = subtitleCallback,
            callback = callback
        )
    }
}

package com.qudratplay

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * qudratplay.com is a WordPress + Elementor site.
 *  - a series is a category page:  /category/<slug>/   (episode list in #qpa-episodes)
 *  - an episode is a normal post:  /<slug>/            (Server 1 / Server 2 embeds + pixeldrain downloads)
 */
class QudratPlayProvider : MainAPI() {
    override var mainUrl = "https://qudratplay.com"
    override var name = "QudratPlay"
    override var lang = "ur"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.TvSeries)

    override val mainPage = mainPageOf(
        "series" to "Series",
        "latest" to "Latest Episodes",
    )

    // ------------------------------------------------------------------ helpers

    private val episodeRegex = Regex("""(?i)episode\s*[-:.]?\s*0?(\d+)""")
    private val dateTextRegex = Regex("""[A-Z][a-z]{2}\s+\d{1,2},\s+\d{4}""")
    private val blockedPathParts = listOf(
        "/category/", "/tag/", "/author/", "/page/", "/feed", "/wp-", "/about-us",
        "/privacy-policy", "/dmca", "/contact"
    )

    private fun normalize(url: String): String {
        val u = url.substringBefore('#').substringBefore('?')
        return if (u.endsWith("/")) u else "$u/"
    }

    private fun isCategory(url: String) = url.contains("/category/")

    private fun isEpisodeLink(url: String): Boolean {
        val u = normalize(url)
        if (!u.startsWith(mainUrl)) return false
        if (u.trimEnd('/') == mainUrl) return false
        return blockedPathParts.none { u.contains(it) }
    }

    private fun slugToTitle(url: String): String =
        url.trimEnd('/').substringAfterLast('/')
            .replace('-', ' ')
            .split(' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

    /** "Teskilat Episode 194 in Urdu Subtitles Qudrat Play" -> "Teskilat Episode 194" */
    private fun cleanTitle(raw: String): String =
        raw.replace(Regex("""(?i)\s*[-–|:]?\s*(?:with\s+|in\s+|i̇n\s+|İn\s+)?urdu\b.*$"""), "")
            .replace(Regex("""(?i)\s*qudrat\s*play.*$"""), "")
            .trim()
            .ifBlank { raw.trim() }

    /** "Teskilat Teskilat" -> "Teskilat" */
    private fun dedupeHalf(text: String): String {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size >= 2 && words.size % 2 == 0) {
            val h = words.size / 2
            if (words.subList(0, h) == words.subList(h, words.size)) return words.subList(0, h).joinToString(" ")
        }
        return words.joinToString(" ")
    }

    private fun Element.imgUrl(): String? {
        val img = selectFirst("img") ?: return null
        val src = listOf("data-lazy-src", "data-src", "data-lazy", "src")
            .map { img.attr(it) }
            .firstOrNull { it.isNotBlank() && !it.startsWith("data:") }
            ?: img.attr("srcset").split(",").firstOrNull()?.trim()?.substringBefore(" ")
                ?.takeIf { it.isNotBlank() }
        return fixUrlNull(src)
    }

    private fun series(url: String, title: String, poster: String?): SearchResponse =
        newTvSeriesSearchResponse(title, url, TvType.TvSeries) { this.posterUrl = poster }

    /** Series cards (links to /category/...) found anywhere on a page. */
    private fun parseSeries(doc: Document): List<SearchResponse> {
        doc.select("footer, [data-elementor-type=footer]").remove()
        data class Acc(var title: String?, var poster: String?)

        val map = LinkedHashMap<String, Acc>()
        for (a in doc.select("a[href*='/category/']")) {
            val href = normalize(fixUrl(a.attr("href")))
            if (!isCategory(href) || href.contains("whatsapp")) continue

            val rawText = a.text().trim()
            val titleCandidate = a.selectFirst("img")?.attr("alt")?.takeIf { it.isNotBlank() && !it.startsWith("cropped") }
                ?: dedupeHalf(rawText.substringBefore("★"))
            val valid = titleCandidate.isNotBlank() &&
                    !titleCandidate.startsWith("▶") &&
                    !titleCandidate.startsWith("All Episodes", true) &&
                    !titleCandidate.startsWith("Episodes", true)

            val acc = map.getOrPut(href) { Acc(null, null) }
            if (acc.title == null && valid) acc.title = titleCandidate
            if (acc.poster == null) acc.poster = a.imgUrl()
        }
        return map.map { (url, acc) -> series(url, acc.title ?: slugToTitle(url), acc.poster) }
    }

    /** Episode links (anchors that show a "Nov 27, 2026" style date). */
    private fun parseLatest(doc: Document): List<SearchResponse> {
        doc.select("footer, [data-elementor-type=footer]").remove()
        val map = LinkedHashMap<String, SearchResponse>()
        for (a in doc.select("a[href]")) {
            val href = normalize(fixUrl(a.attr("href")))
            if (!isEpisodeLink(href) || isCategory(href)) continue
            if (!dateTextRegex.containsMatchIn(a.text())) continue
            if (href in map) continue
            map[href] = series(href, cleanTitle(slugToTitle(href)), a.imgUrl())
        }
        return map.values.toList()
    }

    // ------------------------------------------------------------------ main page

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request.name, emptyList<SearchResponse>(), hasNext = false)
        val doc = app.get(mainUrl).document
        val items = if (request.data == "series") parseSeries(doc) else parseLatest(doc)
        return newHomePageResponse(request.name, items, hasNext = false)
    }

    // ------------------------------------------------------------------ search

    override suspend fun search(query: String): List<SearchResponse> {
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        val doc = app.get("$mainUrl/?s=$q").document
        doc.select("header, footer, nav, [data-elementor-type=header], [data-elementor-type=footer]").remove()

        val map = LinkedHashMap<String, SearchResponse>()
        for (a in doc.select("a[href]")) {
            val href = normalize(fixUrl(a.attr("href")))
            if (!href.startsWith(mainUrl) || href.trimEnd('/') == mainUrl) continue
            val isCat = isCategory(href)
            if (!isCat && !isEpisodeLink(href)) continue
            if (href in map) continue
            val text = a.text().trim()
            val title = if (text.isNotBlank() && text.length < 120) cleanTitle(text) else cleanTitle(slugToTitle(href))
            map[href] = series(href, title, a.imgUrl())
        }
        return map.values.toList()
    }

    // ------------------------------------------------------------------ details

    private data class Ep(val url: String, val name: String, val number: Int?)

    private fun parseEpisodes(scope: Element): List<Ep> {
        val out = LinkedHashMap<String, Ep>()
        for (a in scope.select("a[href]")) {
            val href = normalize(fixUrl(a.attr("href")))
            if (!isEpisodeLink(href)) continue
            val text = a.text().substringBefore("Server 1").trim()
            if (text.isBlank()) continue
            if (text.startsWith("Join", true) || text.contains("Download", true) && !episodeRegex.containsMatchIn(text)) continue
            if (text.startsWith("←") || text.startsWith("Next") || text.contains("Previous")) continue

            val num = episodeRegex.find(text)?.groupValues?.get(1)?.toIntOrNull()
                ?: episodeRegex.find(href)?.groupValues?.get(1)?.toIntOrNull()
            val name = if (num != null) "Episode $num" else cleanTitle(text)
            out.putIfAbsent(href, Ep(href, name, num))
        }
        return out.values.toList()
    }

    private fun List<Ep>.toEpisodes(): List<Episode> =
        sortedWith(compareBy<Ep> { it.number ?: Int.MAX_VALUE }).map { ep ->
            newEpisode(ep.url) {
                this.name = ep.name
                this.episode = ep.number
            }
        }

    private fun pagePoster(doc: Document): String? {
        fixUrlNull(doc.selectFirst("meta[property=og:image]")?.attr("content"))?.let { return it }
        return doc.select("img").map { it.attr("data-lazy-src").ifBlank { it.attr("data-src").ifBlank { it.attr("src") } } }
            .firstOrNull { it.contains("/wp-content/uploads/") && !it.contains("cropped") }
            ?.let { fixUrlNull(it) }
    }

    override suspend fun load(url: String): LoadResponse? {
        val clean = normalize(url)
        val doc = app.get(clean).document
        val plot = doc.selectFirst("meta[property=og:description], meta[name=description]")?.attr("content")
        val poster = pagePoster(doc)

        // ---- series page
        if (isCategory(clean)) {
            val title = doc.selectFirst("h1")?.text()?.trim() ?: slugToTitle(clean)
            val scope = doc.selectFirst("#qpa-episodes") ?: run {
                doc.select("footer, [data-elementor-type=footer], [data-elementor-type=header]").remove()
                doc.body()
            }
            val episodes = parseEpisodes(scope).toEpisodes()
            return newTvSeriesLoadResponse(title, clean, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.plot = plot
            }
        }

        // ---- episode page: prefer the full series if the page links to its category
        val h1 = doc.selectFirst("h1")?.text()?.trim() ?: slugToTitle(clean)
        // the top menu links to other series; ignore it so we never pick the wrong one
        doc.select("header, nav, footer, [data-elementor-type=header], [data-elementor-type=footer]").remove()
        val catUrl = doc.select("a[href*='/category/']")
            .map { normalize(fixUrl(it.attr("href"))) }
            .firstOrNull { !it.contains("whatsapp") }

        if (catUrl != null) {
            val series = runCatching { load(catUrl) }.getOrNull()
            if (series is TvSeriesLoadResponse && series.episodes.isNotEmpty()) {
                val has = series.episodes.any { normalize(it.data) == clean }
                if (has) return series
            }
        }

        // otherwise: this episode + the sibling links the page shows ("More Episodes", prev/next)
        doc.select("footer, [data-elementor-type=footer], [data-elementor-type=header]").remove()
        val siblings = parseEpisodes(doc.body()).toMutableList()
        if (siblings.none { it.url == clean }) {
            val num = episodeRegex.find(h1)?.groupValues?.get(1)?.toIntOrNull()
            siblings.add(Ep(clean, if (num != null) "Episode $num" else cleanTitle(h1), num))
        }
        val seriesTitle = cleanTitle(h1).replace(Regex("""(?i)\s*episode.*$"""), "").ifBlank { cleanTitle(h1) }
        return newTvSeriesLoadResponse(seriesTitle, clean, TvType.TvSeries, siblings.toEpisodes()) {
            this.posterUrl = poster
            this.plot = plot
        }
    }

    // ------------------------------------------------------------------ links

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val html = app.get(data, referer = mainUrl).text
        return LinkScraper.resolve(
            pageUrl = data,
            html = html,
            ownHosts = listOf("qudratplay.com"),
            label = "Server",
            subtitleCallback = subtitleCallback,
            callback = callback
        )
    }
}

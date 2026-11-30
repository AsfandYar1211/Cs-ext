package com.historicalpoint

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * historicalpoint.com is a WordPress site (Jannah theme).
 *  - every series is a category:      /category/<slug>/         (paginated: /page/2/)
 *  - every episode is a post:         /<slug>/
 *  - the episode page lists "Server 1 / Server 2" embeds (vidara.to, ok.ru ...) and
 *    pixeldrain download links (720P / 1080P / BluRay).
 */
class HistoricalPointProvider : MainAPI() {
    override var mainUrl = "https://historicalpoint.com"
    override var name = "HistoricalPoint"
    override var lang = "ur"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.TvSeries)

    /** card title to category slug (from the site's category list) */
    private val seriesList: List<Pair<String, String>> = listOf(
        "Sultan Muhammad Fateh" to "sultan-muhammad-fateh",
        "Teskilat" to "teskilat-series",
        "Kurulus Osman" to "kurulus-osman",
        "Salahuddin Ayubi" to "salahuddin-ayubi",
        "Ibn-i Sina" to "ibn-i-sina",
        "Kurulus Orhan" to "kurulus-orhan",
        "Vefa Sultan" to "vefa-sultan",
        "Al-Hashasheen" to "al-hashasheen",
        "Jalaluddin Rumi" to "rumi",
        "The Great Seljuk" to "the-great-seljuk",
        "Imam Ghazali" to "imam-ghazali",
        "Alp Arslan Buyuk Selcuklu" to "alp-arslan-buyuk-selcuklu",
        "Kizil Elma" to "kizil-elma",
        "Ask ve Taht (Ishq or Takht)" to "ask-ve-taht",
        "Mahsusa" to "mahsusa",
        "Kurulus Osmancik" to "kurulus-osmancik",
        "Turkish Movies" to "movies",
    )

    override val mainPage = mainPageOf(
        "latest" to "Latest Episodes",
        "series" to "All Series",
    )

    // ------------------------------------------------------------------ helpers

    private data class Post(val url: String, val title: String, val poster: String?)

    private val episodeRegex = Regex("""(?i)episode\s*[-:.]?\s*0?(\d+)""")
    private val junkTitleRegex =
        Regex("""(?i)continue reading|leave a comment|read more|^\d+\s+comments?$|^\W*$""")

    /** single-segment pages that are not episodes */
    private val blockedSlugs = setOf(
        "about-us", "contact-us", "disclaimer", "dmca", "legal-disclaimer", "privacy-policy",
        "terms-and-conditions", "request-for-data-deletion", "historicalpoint-privacy-policy",
        "sc-helper", "sc-helper-2", "blogpost", "blog", "turkish-movies"
    )

    /** categories that are articles, not series */
    private val nonSeriesCategories = setOf("blog", "blogpost", "trending", "movies-2")

    // site chrome / sidebars that contain unrelated "latest posts" links
    private val noiseSelector =
        "#theme-header, #main-nav, nav, #footer, #site-info, aside, .sidebar, #sidebar, .widget, " +
                ".related-posts, .mag-box, #comments, .comments-area, .post-footer-on-bottom"

    private val posterCache = ConcurrentHashMap<String, String>()

    private fun normalize(url: String): String {
        val u = url.substringBefore('#').substringBefore('?')
        return if (u.endsWith("/")) u else "$u/"
    }

    private fun categoryUrl(slug: String) = "$mainUrl/category/$slug/"
    private fun slugOf(url: String) = url.trimEnd('/').substringAfterLast('/')

    /** a post url = same host, exactly one path segment, not a utility page */
    private fun isPostUrl(url: String): Boolean {
        val u = normalize(url)
        if (!u.startsWith("$mainUrl/")) return false
        val segs = u.removePrefix("$mainUrl/").trim('/').split('/')
        if (segs.size != 1 || segs[0].isBlank()) return false
        val s = segs[0]
        if (s in blockedSlugs) return false
        return listOf("category", "tag", "author", "page", "wp-", "feed").none { s.startsWith(it) }
    }

    private fun slugToTitle(url: String): String =
        url.trimEnd('/').substringAfterLast('/')
            .replace('-', ' ')
            .split(' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

    /** "Teskilat Episode 194 with Urdu Subtitles – Watch Online in HD" -> "Teskilat Episode 194" */
    private fun cleanTitle(raw: String): String =
        raw.replace(Regex("""(?i)\s*[-–|:]?\s*(?:with\s+|in\s+)?urdu\s*sub(?:title)?s?.*$"""), "")
            .replace(Regex("""(?i)\s*[-–|:]\s*watch\s+online.*$"""), "")
            .trim()
            .ifBlank { raw.trim() }

    private fun Element.imgUrl(): String? {
        val img = selectFirst("img") ?: return null
        val src = listOf("data-lazy-src", "data-src", "data-lazy", "src")
            .map { img.attr(it) }
            .firstOrNull { it.isNotBlank() && !it.startsWith("data:") }
            ?: img.attr("srcset").split(",").firstOrNull()?.trim()?.substringBefore(" ")
                ?.takeIf { it.isNotBlank() }
        return fixUrlNull(src)
    }

    /** Episode posts in the MAIN list of a category / search page (sidebars are ignored). */
    private fun parsePosts(doc: Document): List<Post> {
        doc.select(noiseSelector).remove()

        val items = doc.select("#posts-container li.post-item, .posts-items li.post-item, li.post-item")
        val roots: List<Element> = when {
            items.isNotEmpty() -> items
            doc.select("article").isNotEmpty() -> doc.select("article")
            else -> listOf(doc.body())
        }

        val map = LinkedHashMap<String, Post>()
        for (root in roots) {
            val rootPoster = if (root === doc.body()) null else root.imgUrl()
            for (a in root.select("a[href]")) {
                val href = normalize(fixUrl(a.attr("href")))
                if (!isPostUrl(href)) continue

                var title = a.text().trim()
                if (title.length > 120 || junkTitleRegex.containsMatchIn(title)) title = ""

                val prev = map[href]
                val best = listOfNotNull(prev?.title, title).firstOrNull { it.isNotBlank() } ?: ""
                map[href] = Post(href, best, prev?.poster ?: a.imgUrl() ?: rootPoster)
            }
        }
        return map.values.map { if (it.title.isBlank()) it.copy(title = slugToTitle(it.url)) else it }
    }

    private fun Post.toEpisodeCard(): SearchResponse =
        newTvSeriesSearchResponse(cleanTitle(title), url, TvType.TvSeries) { this.posterUrl = poster }

    private fun categoryPageUrl(base: String, page: Int) =
        if (page <= 1) base else base.trimEnd('/') + "/page/$page/"

    private suspend fun posterFor(catUrl: String): String? {
        posterCache[catUrl]?.let { return it.ifBlank { null } }
        val p = runCatching {
            parsePosts(app.get(catUrl).document).firstNotNullOfOrNull { it.poster }
        }.getOrNull()
        posterCache[catUrl] = p ?: ""
        return p
    }

    private suspend fun seriesCard(title: String, slug: String): SearchResponse {
        val url = categoryUrl(slug)
        val poster = posterFor(url)
        return newTvSeriesSearchResponse(title, url, TvType.TvSeries) { this.posterUrl = poster }
    }

    private suspend fun crawlCategory(catUrl: String, maxPages: Int = 40): List<Post> {
        val seen = LinkedHashMap<String, Post>()
        for (page in 1..maxPages) {
            val res = runCatching { app.get(categoryPageUrl(catUrl, page)) }.getOrNull() ?: break
            if (!res.isSuccessful) break
            val fresh = parsePosts(res.document).filter { it.url !in seen }
            if (fresh.isEmpty()) break
            fresh.forEach { seen[it.url] = it }
        }
        return seen.values.toList()
    }

    // ------------------------------------------------------------------ main page

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val empty = newHomePageResponse(request.name, emptyList<SearchResponse>(), hasNext = false)
        if (page > 1) return empty

        if (request.data == "latest") {
            // "Latest posts" lists on the home page (no sidebar stripping here: that is where they live)
            val doc = app.get(mainUrl).document
            val map = LinkedHashMap<String, Post>()
            for (a in doc.select("a[href]")) {
                val href = normalize(fixUrl(a.attr("href")))
                if (!isPostUrl(href)) continue
                val text = a.text().trim()
                if (!href.contains("episode", true) && !episodeRegex.containsMatchIn(text)) continue

                val title = text.takeIf { it.isNotBlank() && it.length <= 120 && !it.endsWith("ago") }
                val prev = map[href]
                val best = listOfNotNull(prev?.title, title).firstOrNull { it.isNotBlank() } ?: ""
                val poster = prev?.poster ?: a.imgUrl() ?: a.parent()?.imgUrl()
                map[href] = Post(href, best, poster)
            }
            val items = map.values
                .map { if (it.title.isBlank()) it.copy(title = slugToTitle(it.url)) else it }
                .map { it.toEpisodeCard() }
            return newHomePageResponse(request.name, items, hasNext = false)
        }

        val items = seriesList.amap { (title, slug) -> seriesCard(title, slug) }
        return newHomePageResponse(request.name, items, hasNext = false)
    }

    // ------------------------------------------------------------------ search

    override suspend fun search(query: String): List<SearchResponse> {
        val tokens = query.lowercase().split(" ").filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()

        val matching = seriesList.filter { (title, slug) ->
            val hay = "$title $slug".lowercase()
            tokens.all { it in hay }
        }
        val series = matching.amap { (title, slug) -> seriesCard(title, slug) }

        val q = java.net.URLEncoder.encode(query, "UTF-8")
        val episodes = runCatching {
            parsePosts(app.get("$mainUrl/?s=$q").document).map { it.toEpisodeCard() }
        }.getOrDefault(emptyList())

        return series + episodes
    }

    // ------------------------------------------------------------------ details

    private fun Post.toEpisode(): Episode {
        val num = episodeRegex.find(title)?.groupValues?.get(1)?.toIntOrNull()
            ?: episodeRegex.find(url)?.groupValues?.get(1)?.toIntOrNull()
        return newEpisode(url) {
            this.name = if (num != null) "Episode $num" else cleanTitle(title)
            this.episode = num
            this.posterUrl = poster
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val clean = normalize(url)

        // 1) a series (category)
        if (clean.contains("/category/")) {
            val slug = slugOf(clean)
            val title = seriesList.firstOrNull { it.second == slug }?.first
                ?: app.get(clean).document.selectFirst("h1")?.text()
                    ?.replace(Regex("""(?i)^category:\s*"""), "")?.trim()
                ?: slugToTitle(clean)
            return buildSeries(clean, title, null, null)
        }

        // 2) an episode -> open its series
        val doc = app.get(clean).document
        val pageTitle = doc.selectFirst("h1")?.text()?.trim() ?: slugToTitle(clean)
        val poster = fixUrlNull(doc.selectFirst("meta[property=og:image]")?.attr("content"))
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")

        // category link in the post header / breadcrumb (NOT the top menu)
        var catSlug: String? = doc.select(
            ".entry-header-outer a[href*='/category/'], #breadcrumb a[href*='/category/'], " +
                    ".post-cat-wrap a[href*='/category/'], .breadcrumb a[href*='/category/']"
        ).map { slugOf(normalize(fixUrl(it.attr("href")))) }
            .firstOrNull { it !in nonSeriesCategories }

        // fallback: recognise the series from the episode's own url
        if (catSlug == null) {
            catSlug = seriesList.firstOrNull { (_, slug) ->
                clean.contains(slug.removeSuffix("-series"), ignoreCase = true)
            }?.second
        }

        if (catSlug != null) {
            val catUrl = categoryUrl(catSlug)
            val title = seriesList.firstOrNull { it.second == catSlug }?.first ?: slugToTitle(catUrl)
            return buildSeries(catUrl, title, clean to Post(clean, pageTitle, poster), plot)
        }

        // last resort: just this episode
        val ep = Post(clean, pageTitle, poster).toEpisode()
        return newTvSeriesLoadResponse(cleanTitle(pageTitle), clean, TvType.TvSeries, listOf(ep)) {
            this.posterUrl = poster
            this.plot = plot
        }
    }

    private suspend fun buildSeries(
        catUrl: String,
        title: String,
        mustInclude: Pair<String, Post>?,
        plot: String?
    ): LoadResponse {
        val posts = LinkedHashMap<String, Post>()
        crawlCategory(catUrl).forEach { posts[it.url] = it }
        if (mustInclude != null && mustInclude.first !in posts) posts[mustInclude.first] = mustInclude.second

        val episodes = posts.values
            .map { it.toEpisode() }
            .sortedWith(compareBy<Episode> { it.episode ?: Int.MAX_VALUE })

        val poster = posts.values.firstNotNullOfOrNull { it.poster }
        return newTvSeriesLoadResponse(title, catUrl, TvType.TvSeries, episodes) {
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
            ownHosts = listOf("historicalpoint.com"),
            label = "Server",
            subtitleCallback = subtitleCallback,
            callback = callback
        )
    }
}

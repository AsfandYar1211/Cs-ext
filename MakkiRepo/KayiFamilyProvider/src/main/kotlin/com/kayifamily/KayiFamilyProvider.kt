package com.kayifamily

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * kayifamily.com is a WordPress site (Jannah theme) with English subtitles.
 *  - every series season is a category:  /category/<slug>/        (paginated: /page/2/)
 *  - every episode is a post:            /<slug>/
 *  - the episode page has "Source 1 / 2 / 3" players (e.g. kayihome.xyz/player/index.php?data=...)
 *
 * Home page rows show SERIES cards (one per season). Opening one lists only its episodes.
 */
class KayiFamilyProvider : MainAPI() {
    override var mainUrl = "https://kayifamily.com"
    override var name = "KayiFamily"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.TvSeries)

    /** row title -> (card title, category slug)  -- taken from the site's Series menu */
    private val groups: List<Pair<String, List<Pair<String, String>>>> = listOf(
        "Mehmed: Fetihler Sultani" to listOf(
            "Mehmed - Season 4" to "mehmed-fetihler-sultani-season-4",
            "Mehmed - Season 3" to "mehmed-fetihler-sultani-season-3",
            "Mehmed - Season 2" to "mehmed-fetihler-sultani-season-2",
            "Mehmed - Season 1" to "mehmed-fetihler-sultani-english-subtitles-season-1",
        ),
        "Kurulus Osman" to listOf(
            "Kurulus Osman - Season 6" to "kurulus-osman-season-6",
            "Kurulus Osman - Season 5" to "kurulus-osman-season-5-in-english",
            "Kurulus Osman - Season 4" to "kurulus-osman-season-4-in-english",
            "Kurulus Osman - Season 3" to "kurulus-osman-season-3-in-english",
            "Kurulus Osman - Season 2" to "kurulus-osman-season-2-in-english",
            "Kurulus Osman - Season 1" to "kurulus-osman-season-1-in-english",
        ),
        "Payitaht Abdulhamid" to listOf(
            "Payitaht - Season 5" to "payitaht-sultan-abdulhamid-season-5-in-english",
            "Payitaht - Season 4" to "payitaht-sultan-abdulhamid-season-4-in-english",
            "Payitaht - Season 3" to "payitaht-sultan-abdulhamid-season-3-in-english",
            "Payitaht - Season 2" to "payitaht-sultan-abdulhamid-season-2-in-english",
            "Payitaht - Season 1" to "payitaht-sultan-abdulhamid-season-1-in-english",
        ),
        "Mevlana Rumi" to listOf(
            "Mevlana Rumi - Season 3" to "mevalan-rumi-season-3",
            "Mevlana Rumi - Season 2" to "mevlana-rumi-season-2",
            "Mevlana Rumi - Season 1" to "mevlana-rumi-season-1-in-english-subs",
        ),
        "Alparslan" to listOf(
            "Alparslan - Season 2" to "alparslan-season-2-in-english",
            "Alparslan - Season 1" to "alparslan-season-1-in-english",
        ),
        "More Series" to listOf(
            "Ask ve Taht (Love & Throne)" to "ask-ve-taht-love-and-throne-season-1",
            "Imam Ghazali" to "imam-ghazali",
            "Kurulus Orhan" to "kurulus-orhan",
            "Abdul Qadir Gilani - Season 2" to "hay-sultan-abdul-qadir-gilani-season-2",
            "Abdul Qadir Gilani - Season 1" to "hay-sultan-abdul-qadir-gilani-season-1",
            "Destan" to "destan-in-english-subtitles",
            "Omar Series" to "omar-series",
        ),
    )

    override val mainPage = mainPageOf(
        *(listOf("latest" to "Latest Episodes") +
                groups.map { "group:${it.first}" to it.first }).toTypedArray()
    )

    // ------------------------------------------------------------------ helpers

    private data class Post(val url: String, val title: String, val poster: String?)

    private val episodeRegex = Regex("""(?i)epi(?:sode)?[\s\-:.]*0?(\d+)""")
    private val junkTitleRegex =
        Regex("""(?i)continue reading|leave a comment|read more|^\d+\s+comments?$|^\W*$""")

    private val blockedSlugs = setOf(
        "about-us", "about", "contact-us", "contact", "disclaimer", "dmca", "privacy-policy",
        "terms-and-conditions", "donate", "sample-page"
    )

    /** categories that are not a series/season */
    private val nonSeriesCategories = setOf("series", "latest-turkish-series-news", "uncategorized")

    private val noiseSelector =
        "#theme-header, #main-nav, nav, #footer, #site-info, aside, .sidebar, #sidebar, .widget, " +
                ".related-posts, .mag-box, #comments, .comments-area"

    private val posterCache = ConcurrentHashMap<String, String>()

    private fun normalize(url: String): String {
        val u = url.substringBefore('#').substringBefore('?')
        return if (u.endsWith("/")) u else "$u/"
    }

    private fun categoryUrl(slug: String) = "$mainUrl/category/$slug/"
    private fun slugOf(url: String) = url.trimEnd('/').substringAfterLast('/')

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

    /** "Alparslan Season 2 Episode 60 with English Subtitles" -> "Alparslan Season 2 Episode 60" */
    private fun cleanTitle(raw: String): String =
        raw.replace(Regex("""(?i)\s*[-–|:]?\s*(?:with\s+|in\s+)?english\s*sub(?:title)?s?.*$"""), "")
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
            val doc = app.get(mainUrl).document
            val map = LinkedHashMap<String, Post>()
            for (a in doc.select("a[href]")) {
                val href = normalize(fixUrl(a.attr("href")))
                if (!isPostUrl(href) || !href.contains("epi", true)) continue

                val text = a.text().trim()
                val title = text.takeIf { it.isNotBlank() && it.length <= 120 }
                val prev = map[href]
                val best = listOfNotNull(prev?.title, title).firstOrNull { it.isNotBlank() } ?: ""
                map[href] = Post(href, best, prev?.poster ?: a.imgUrl() ?: a.parent()?.imgUrl())
            }
            val items = map.values
                .map { if (it.title.isBlank()) it.copy(title = slugToTitle(it.url)) else it }
                .take(24)
                .map { it.toEpisodeCard() }
            return newHomePageResponse(request.name, items, hasNext = false)
        }

        val group = groups.firstOrNull { "group:${it.first}" == request.data } ?: return empty
        val items = group.second.amap { (title, slug) -> seriesCard(title, slug) }
        return newHomePageResponse(request.name, items, hasNext = false)
    }

    // ------------------------------------------------------------------ search

    override suspend fun search(query: String): List<SearchResponse> {
        val tokens = query.lowercase().split(" ").filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()

        val matching = groups.flatMap { it.second }.filter { (title, slug) ->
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

        // 1) a series season (category) -> its episodes
        if (clean.contains("/category/")) {
            val slug = slugOf(clean)
            val title = groups.flatMap { it.second }.firstOrNull { it.second == slug }?.first
                ?: app.get(clean).document.selectFirst("h1")?.text()?.trim()
                ?: slugToTitle(clean)
            return buildSeries(clean, title, null, null)
        }

        // 2) a single episode -> open the season it belongs to
        val doc = app.get(clean).document
        val pageTitle = doc.selectFirst("h1")?.text()?.trim() ?: slugToTitle(clean)
        val poster = fixUrlNull(doc.selectFirst("meta[property=og:image]")?.attr("content"))
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")

        // breadcrumb: Home / <season category> / <episode>   (the deepest category is the season)
        val crumbs = doc.select("#breadcrumb a[href*='/category/'], .breadcrumb a[href*='/category/']")
            .map { slugOf(normalize(fixUrl(it.attr("href")))) }
            .filter { it !in nonSeriesCategories }
        var catSlug: String? = crumbs.lastOrNull()
        if (catSlug == null) {
            catSlug = doc.select(".entry-header-outer a[href*='/category/'], .post-cat-wrap a[href*='/category/']")
                .map { slugOf(normalize(fixUrl(it.attr("href")))) }
                .firstOrNull { it !in nonSeriesCategories }
        }

        if (catSlug != null) {
            val catUrl = categoryUrl(catSlug)
            val title = groups.flatMap { it.second }.firstOrNull { it.second == catSlug }?.first
                ?: doc.select("#breadcrumb a[href*='/category/'], .post-cat-wrap a[href*='/category/']")
                    .lastOrNull { slugOf(normalize(fixUrl(it.attr("href")))) == catSlug }
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: slugToTitle(catUrl)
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
            ownHosts = listOf("kayifamily.com", "herbalstems.co.uk", "gofundme.com"),
            label = "Source",
            subtitleCallback = subtitleCallback,
            callback = callback
        )
    }
}

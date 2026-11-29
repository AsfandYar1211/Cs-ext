package com.giveme5

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * giveme5.co is a WordPress blog (Flatsome theme).
 *  - every series (or season) is a WordPress category:  /category/<slug>/   (paginated: /page/2/)
 *  - every episode is a post:                           /YYYY/MM/DD/<slug>/
 *  - the episode page embeds the video (vidmoly, ok.ru, pixeldrain ...)
 *
 * Home page rows show SERIES cards (one card per category). Opening a card lists
 * only the episodes of that category.
 */
class GiveMe5Provider : MainAPI() {
    override var mainUrl = "https://giveme5.co"
    override var name = "GiveMe5"
    override var lang = "ur"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.TvSeries)

    /** row title -> list of (card title, category slug) */
    private val groups: List<Pair<String, List<Pair<String, String>>>> = listOf(
        "Sultan Mehmed Fateh" to listOf(
            "Sultan Mehmed Fateh - Season 4" to "sultan-m-fateh-s4",
            "Sultan Mehmed Fateh - Season 2" to "sultan-m-fateh-s2",
            "Sultan Mehmed Fateh - Season 1" to "sultan-mehmed-fateh",
        ),
        "Kurulus Osman" to listOf(
            "Kurulus Osman - Season 6 (all episodes)" to "ko-6",
            "Kurulus Osman - Season 6" to "osman-s6",
            "Kurulus Osman - Season 5" to "osman-s5",
            "Kurulus Osman - Season 4" to "osman-s4",
            "Kurulus Osman - Season 3" to "osman-s3",
            "Kurulus Osman - Season 2" to "osman-s2",
            "Kurulus Osman - Season 1" to "osman-s1",
        ),
        "Dirilis Ertugrul" to listOf(
            "Dirilis Ertugrul - Season 1" to "de-1",
            "Dirilis Ertugrul - Season 2" to "ertugrul-season-2",
            "Dirilis Ertugrul - Season 3" to "ertugrul-season-3",
            "Dirilis Ertugrul - Season 4" to "ertugrul-season-4",
            "Dirilis Ertugrul - Season 5" to "ertugrul-season-5",
        ),
        "Great Seljuk" to listOf(
            "Great Seljuk - Season 1" to "great-seljuk-1",
            "Great Seljuk - Season 2" to "great-seljuk-2",
            "Great Seljuk - Season 3" to "great-seljuk-3",
        ),
        "Salahuddin Ayubi" to listOf(
            "Salahuddin Ayubi - Season 1" to "salahuddin-ayubi",
            "Salahuddin Ayubi - Season 2" to "salahuddin-ayubi-s2",
        ),
        "Sultan Abdul Hameed" to listOf(
            "Sultan Abdul Hameed - Season 1" to "sultan-ah-1",
            "Sultan Abdul Hameed - Season 2" to "sultan-ah-2",
            "Sultan Abdul Hameed - Season 3" to "sultan-ah-3",
        ),
        "More Series" to listOf(
            "Kurulus Orhan" to "kurulus-orhan",
            "Kurulus" to "kurulus",
            "Barbaroslar - Season 1" to "barbaroslar-season-1",
            "Barbaroslar - Season 2" to "barbaroslar-season2",
            "Mavera" to "mavera-season-1",
            "Mehmetcik" to "mehmetcik-season-1",
            "Mendirman" to "mendirman-season-1",
            "Destan" to "destan",
            "Emaan" to "emaan",
            "Haci Bayram Veli" to "haci-bayram-veli",
            "Films" to "films",
        ),
    )

    override val mainPage = mainPageOf(
        *(listOf("latest" to "Latest Episodes") +
                groups.map { "group:${it.first}" to it.first }).toTypedArray()
    )

    // ------------------------------------------------------------------ helpers

    private data class Post(val url: String, val title: String, val poster: String?)

    private val postUrlRegex =
        Regex("""^https?://(?:www\.)?giveme5\.co/\d{4}/\d{2}/\d{2}/[^/?#]+""")
    private val dateRegex = Regex("""/(\d{4})/(\d{2})/(\d{2})/""")
    private val episodeRegex = Regex("""(?i)episode\s*[-:.]?\s*0?(\d+)""")
    private val junkTitleRegex =
        Regex("""(?i)continue reading|leave a comment|read more|^\d+\s+comments?$|^\W*$""")

    // site chrome / sidebars that contain unrelated "latest posts" links
    private val noiseSelector =
        "#header, .header-wrapper, #footer, .footer-wrapper, .absolute-footer, aside, .widget, " +
                ".widget-area, .sidebar, .post-sidebar, #secondary, #comments, .comments-area, " +
                ".related-posts, nav"

    private val posterCache = ConcurrentHashMap<String, String>()

    private fun normalize(url: String): String {
        val u = url.substringBefore('#').substringBefore('?')
        return if (u.endsWith("/")) u else "$u/"
    }

    private fun categoryUrl(slug: String) = "$mainUrl/category/$slug/"
    private fun slugOf(url: String) = url.trimEnd('/').substringAfterLast('/')

    private fun slugToTitle(url: String): String =
        url.trimEnd('/').substringAfterLast('/')
            .replace('-', ' ')
            .split(' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

    /** "... Episode 92 with Urdu Subtitles by GiveMe5" -> "... Episode 92" */
    private fun cleanTitle(raw: String): String =
        raw.replace(Regex("""(?i)\s*[-–|:]?\s*(?:with\s+|in\s+)?urdu\s*(?:sub|dub).*$"""), "")
            .replace(Regex("""(?i)\s*by\s*giveme5.*$"""), "")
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

    private fun dateKey(url: String): Int {
        val m = dateRegex.find(url) ?: return 0
        return m.groupValues[1].toInt() * 10000 + m.groupValues[2].toInt() * 100 + m.groupValues[3].toInt()
    }

    /**
     * Finds the episode posts in the MAIN content of a page.
     * @param categorySlug when given, posts that WordPress tags with a different category are dropped
     *        (this is what stops one series showing another series' episodes).
     */
    private fun parsePosts(doc: Document, categorySlug: String? = null): List<Post> {
        doc.select(noiseSelector).remove()
        val articles = doc.select("article")
        val roots: List<Element> = if (articles.isNotEmpty()) articles else listOf(doc.body())
        val bodyIsRoot = articles.isEmpty()

        val map = LinkedHashMap<String, Post>()
        for (root in roots) {
            if (categorySlug != null && !bodyIsRoot) {
                val cats = root.classNames().filter { it.startsWith("category-") }
                if (cats.isNotEmpty() && "category-$categorySlug" !in cats) continue
            }
            for (a in root.select("a[href]")) {
                val href = normalize(fixUrl(a.attr("href")))
                if (!postUrlRegex.containsMatchIn(href)) continue

                var title = a.text().trim()
                if (title.length > 110 || junkTitleRegex.containsMatchIn(title)) title = ""

                val poster = a.imgUrl() ?: if (bodyIsRoot) null else root.imgUrl()
                val prev = map[href]
                val best = listOfNotNull(prev?.title, title).firstOrNull { it.isNotBlank() } ?: ""
                map[href] = Post(href, best, prev?.poster ?: poster)
            }
        }
        return map.values.map {
            if (it.title.isBlank()) it.copy(title = slugToTitle(it.url)) else it
        }
    }

    private fun Post.toEpisodeCard(): SearchResponse =
        newTvSeriesSearchResponse(cleanTitle(title), url, TvType.TvSeries) {
            this.posterUrl = poster
        }

    private fun categoryPageUrl(base: String, page: Int) =
        if (page <= 1) base else base.trimEnd('/') + "/page/$page/"

    /** Poster of a series = thumbnail of its newest episode (cached). */
    private suspend fun posterFor(catUrl: String): String? {
        posterCache[catUrl]?.let { return it.ifBlank { null } }
        val p = runCatching {
            parsePosts(app.get(catUrl).document, slugOf(catUrl)).firstNotNullOfOrNull { it.poster }
        }.getOrNull()
        posterCache[catUrl] = p ?: ""
        return p
    }

    private suspend fun seriesCard(title: String, slug: String): SearchResponse {
        val url = categoryUrl(slug)
        val poster = posterFor(url)
        return newTvSeriesSearchResponse(title, url, TvType.TvSeries) { this.posterUrl = poster }
    }

    /** Walks /page/1, /page/2 ... of a category until it runs out of posts. */
    private suspend fun crawlCategory(catUrl: String, maxPages: Int = 40): List<Post> {
        val slug = slugOf(catUrl)
        val seen = LinkedHashMap<String, Post>()
        for (page in 1..maxPages) {
            val res = runCatching { app.get(categoryPageUrl(catUrl, page)) }.getOrNull() ?: break
            if (!res.isSuccessful) break
            val fresh = parsePosts(res.document, slug).filter { it.url !in seen }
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
            val items = parsePosts(app.get(mainUrl).document).map { it.toEpisodeCard() }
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

        // 1) series whose name matches
        val matching = groups.flatMap { it.second }.filter { (title, slug) ->
            val hay = "$title $slug".lowercase()
            tokens.all { it in hay }
        }
        val series = matching.amap { (title, slug) -> seriesCard(title, slug) }

        // 2) individual episodes from the site search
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

        // 1) a series (category) -> its episodes, nothing else
        if (clean.contains("/category/")) {
            val doc = app.get(clean).document
            val title = doc.selectFirst("h1")?.text()
                ?.replace(Regex("""(?i)^category archives:\s*"""), "")?.trim()
                ?: groups.flatMap { it.second }.firstOrNull { it.second == slugOf(clean) }?.first
                ?: slugToTitle(clean)
            return buildSeries(clean, title, null, null)
        }

        // 2) a single episode -> open the series (category) it belongs to
        val doc = app.get(clean).document
        val pageTitle = doc.selectFirst("h1")?.text()?.trim() ?: slugToTitle(clean)
        val poster = fixUrlNull(doc.selectFirst("meta[property=og:image]")?.attr("content"))
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")

        val article = doc.selectFirst("article")
        var catLink: Element? = article?.select("a[href*='/category/']")
            ?.firstOrNull { !it.attr("href").contains("/category/blog") }
        if (catLink == null) {
            doc.select(noiseSelector).remove()
            catLink = doc.select("a[href*='/category/']")
                .firstOrNull { !it.attr("href").contains("/category/blog") }
        }

        var catUrl: String? = catLink?.let { normalize(fixUrl(it.attr("href"))) }
        var catName: String? = catLink?.text()?.trim()?.takeIf { it.isNotBlank() }
        if (catUrl == null) {
            // WordPress also puts "category-<slug>" on the post's CSS classes
            val slug = article?.classNames()
                ?.firstOrNull { it.startsWith("category-") && it != "category-blog" && it != "category-uncategorized" }
                ?.removePrefix("category-")
            if (slug != null) catUrl = categoryUrl(slug)
        }

        if (catUrl != null) {
            val slug = slugOf(catUrl)
            val known = groups.flatMap { it.second }.firstOrNull { it.second == slug }?.first
            return buildSeries(catUrl, known ?: catName ?: slugToTitle(catUrl), clean to Post(clean, pageTitle, poster), plot)
        }

        // fallback: just this episode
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
            .sortedWith(compareBy<Episode>({ it.episode ?: Int.MAX_VALUE }, { dateKey(it.data) }))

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
            ownHosts = listOf("giveme5.co", "higiveme5.wixsite.com"),
            label = "Link",
            subtitleCallback = subtitleCallback,
            callback = callback
        )
    }
}

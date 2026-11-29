package com.giveme5

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * giveme5.co is a WordPress blog (Flatsome theme).
 *  - every series is a WordPress category:   /category/<slug>/   (paginated: /page/2/)
 *  - every episode is a post:                /YYYY/MM/DD/<slug>/
 *  - the episode page embeds several video parts (vidmoly, ok.ru, pixeldrain ...)
 */
class GiveMe5Provider : MainAPI() {
    override var mainUrl = "https://giveme5.co"
    override var name = "GiveMe5"
    override var lang = "ur"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.TvSeries)

    // name to category slug (taken from https://giveme5.co/categories/)
    private val categories = listOf(
        "Sultan M Fateh S4" to "sultan-m-fateh-s4",
        "Sultan M Fateh S2" to "sultan-m-fateh-s2",
        "Sultan Mehmed Fateh" to "sultan-mehmed-fateh",
        "Kurulus Orhan" to "kurulus-orhan",
        "Kurulus" to "kurulus",
        "Osman S6 (all)" to "ko-6",
        "Osman S6" to "osman-s6",
        "Osman S5" to "osman-s5",
        "Osman S4" to "osman-s4",
        "Osman S3" to "osman-s3",
        "Osman S2" to "osman-s2",
        "Osman S1" to "osman-s1",
        "Ertugrul Season 1" to "de-1",
        "Ertugrul Season 2" to "ertugrul-season-2",
        "Ertugrul Season 3" to "ertugrul-season-3",
        "Ertugrul Season 4" to "ertugrul-season-4",
        "Ertugrul Season 5" to "ertugrul-season-5",
        "Great Seljuk 1" to "great-seljuk-1",
        "Great Seljuk 2" to "great-seljuk-2",
        "Great Seljuk 3" to "great-seljuk-3",
        "Salahuddin Ayubi" to "salahuddin-ayubi",
        "Salahuddin Ayubi S2" to "salahuddin-ayubi-s2",
        "Sultan AH 1" to "sultan-ah-1",
        "Sultan AH 2" to "sultan-ah-2",
        "Sultan AH 3" to "sultan-ah-3",
        "Barbaroslar Season 1" to "barbaroslar-season-1",
        "Barbaroslar Season 2" to "barbaroslar-season2",
        "Mavera Season 1" to "mavera-season-1",
        "Mehmetcik Season 1" to "mehmetcik-season-1",
        "Mendirman Season 1" to "mendirman-season-1",
        "Destan" to "destan",
        "Emaan" to "emaan",
        "Haci Bayram Veli" to "haci-bayram-veli",
        "Films" to "films",
    )

    override val mainPage = mainPageOf(
        *(listOf("latest" to "Latest Episodes") +
                categories.map { "https://giveme5.co/category/${it.second}/" to it.first }
                ).toTypedArray()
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
                ".sidebar, .post-sidebar, #secondary, #comments, .comments-area, .related-posts, nav"

    private fun normalize(url: String): String {
        val u = url.substringBefore('#').substringBefore('?')
        return if (u.endsWith("/")) u else "$u/"
    }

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

    /** Finds every episode post link in the main content of a page. */
    private fun parsePosts(doc: Document): List<Post> {
        doc.select(noiseSelector).remove()
        val articles = doc.select("article")
        val roots: List<Element> = if (articles.isNotEmpty()) articles else listOf(doc.body())
        val bodyIsRoot = articles.isEmpty()

        val map = LinkedHashMap<String, Post>()
        for (root in roots) {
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

    private fun Post.toSearch(): SearchResponse =
        newTvSeriesSearchResponse(cleanTitle(title), url, TvType.TvSeries) {
            this.posterUrl = poster
        }

    private fun categoryPageUrl(base: String, page: Int) =
        if (page <= 1) base else base.trimEnd('/') + "/page/$page/"

    /** Walks /page/1, /page/2 ... of a category until it runs out of posts. */
    private suspend fun crawlCategory(categoryUrl: String, maxPages: Int = 40): List<Post> {
        val seen = LinkedHashMap<String, Post>()
        for (page in 1..maxPages) {
            val res = runCatching { app.get(categoryPageUrl(categoryUrl, page)) }.getOrNull() ?: break
            if (!res.isSuccessful) break
            val posts = parsePosts(res.document)
            val fresh = posts.filter { it.url !in seen }
            if (fresh.isEmpty()) break
            fresh.forEach { seen[it.url] = it }
        }
        return seen.values.toList()
    }

    // ------------------------------------------------------------------ main page

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (request.data == "latest") {
            if (page > 1) return newHomePageResponse(request.name, emptyList<SearchResponse>(), hasNext = false)
            val items = parsePosts(app.get(mainUrl).document).map { it.toSearch() }
            return newHomePageResponse(request.name, items, hasNext = false)
        }

        val res = runCatching { app.get(categoryPageUrl(request.data, page)) }.getOrNull()
        if (res == null || !res.isSuccessful) {
            return newHomePageResponse(request.name, emptyList<SearchResponse>(), hasNext = false)
        }
        val items = parsePosts(res.document).map { it.toSearch() }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    // ------------------------------------------------------------------ search

    override suspend fun search(query: String): List<SearchResponse> {
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        return parsePosts(app.get("$mainUrl/?s=$q").document).map { it.toSearch() }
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

        // 1) a category page  -> the whole series
        if (clean.contains("/category/")) {
            val doc = app.get(clean).document
            val title = doc.selectFirst("h1")?.text()
                ?.replace(Regex("""(?i)^category archives:\s*"""), "")?.trim()
                ?: slugToTitle(clean)
            return buildSeries(clean, title, null, null)
        }

        // 2) an episode page -> find its series (category) and load that
        val doc = app.get(clean).document
        val pageTitle = doc.selectFirst("h1")?.text()?.trim() ?: slugToTitle(clean)
        val poster = fixUrlNull(doc.selectFirst("meta[property=og:image]")?.attr("content"))
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")

        doc.select(noiseSelector).remove()
        val catLink = doc.select("a[href*='/category/']")
            .firstOrNull { !it.attr("href").contains("/category/blog") }

        if (catLink != null) {
            val catUrl = normalize(fixUrl(catLink.attr("href")))
            val catName = catLink.text().trim().ifBlank { cleanTitle(pageTitle) }
            return buildSeries(catUrl, catName, clean to Post(clean, pageTitle, poster), plot)
        }

        // fallback: just this episode
        val ep = Post(clean, pageTitle, poster).toEpisode()
        return newTvSeriesLoadResponse(cleanTitle(pageTitle), clean, TvType.TvSeries, listOf(ep)) {
            this.posterUrl = poster
            this.plot = plot
        }
    }

    private suspend fun buildSeries(
        categoryUrl: String,
        title: String,
        mustInclude: Pair<String, Post>?,
        plot: String?
    ): LoadResponse {
        val posts = LinkedHashMap<String, Post>()
        crawlCategory(categoryUrl).forEach { posts[it.url] = it }
        if (mustInclude != null && mustInclude.first !in posts) posts[mustInclude.first] = mustInclude.second

        val episodes = posts.values
            .map { it.toEpisode() }
            .sortedWith(compareBy<Episode>({ it.episode ?: Int.MAX_VALUE }, { dateKey(it.data) }))

        val poster = posts.values.firstNotNullOfOrNull { it.poster }
        return newTvSeriesLoadResponse(title, categoryUrl, TvType.TvSeries, episodes) {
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
            label = "Part",
            subtitleCallback = subtitleCallback,
            callback = callback
        )
    }
}

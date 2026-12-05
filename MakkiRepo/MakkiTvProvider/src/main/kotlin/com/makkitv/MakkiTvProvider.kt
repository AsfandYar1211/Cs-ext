package com.makkitv

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * makkitv.com is a WordPress site (GeneratePress theme).
 *  - every series season is a category:   /category/<slug>/     (paginated: /page/2/)
 *  - every episode is a post:             /<slug>/              (post_class carries "category-<slug>")
 *  - series landing pages (/kurulus-osman-season-6-in-urdu-subtitles/) are normal pages
 *  - the episode page embeds the player (host changes: bestwish.lol, brokenb.space, ...)
 *
 * Rows show SERIES cards (one per category). Opening one lists only its own episodes.
 */
class MakkiTvProvider : MainAPI() {
    override var mainUrl = "https://makkitv.com"
    override var name = "MakkiTV"
    override var lang = "ur"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.TvSeries)

    /** row title -> (card title, category slug)   (slugs copied from the site's Categories list) */
    private val groups: List<Pair<String, List<Pair<String, String>>>> = listOf(
        "Teskilat" to listOf(
            "Teskilat - Season 7" to "teskilat-season-7-in-urdu-subtitles",
            "Teskilat - Season 6" to "teskilat-season-6-in-urdu-subtitles",
            "Teskilat - Season 4" to "teskilat-season-4-in-urdu-subtitle",
            "Teskilat - Season 3" to "teskilat-season-3-in-urdu-subtitles",
        ),
        "Mehmed / Sultan Fateh" to listOf(
            "Mehmed Fetihler Sultani - Season 4" to "mehmed-fetihler-sultani-season-4-urdu-subtitles",
            "Mehmed Fetihler Sultani - Season 3" to "mehmed-fetihler-sultani-season-3-in-urdu",
            "Sultan Muhammad Fateh - Season 2" to "sultan-muhammad-fateh-season-2-in-urdu-subtitles-makkitv",
            "Sultan Muhammad Fateh - Season 1" to "sultan-muhammad-fateh-in-urdu-subtitles",
            "Mehmed Bir Cihan Fatihi" to "mehmed-bir-cihan-fatihi-in-urdu-subtitles",
        ),
        "Kurulus Osman" to listOf(
            "Kurulus Osman - Season 6" to "kurulus-osman-season-6-in-urdu-subtitles-makkitv",
            "Kurulus Osman - Season 5" to "kurulus-osman-season-5-in-urdu-subtitles-makkitv",
            "Kurulus Osman - Season 4" to "kurulus-osman-season-4-urdu",
            "Kurulus Osman - Season 3" to "kurulus-osman-season-3-in-urdu-subtitles",
            "Kurulus Osman - Season 2" to "kurulus-osman-season-2-in-urdu-subtitles",
            "Kurulus Osman - Season 1" to "kurulus-osman-season-1-in-urdu-subtitles",
            "Kurulus Orhan - Season 1 (English subs)" to "kurulus-orhan-season-1-in-english-subtitles",
        ),
        "Alparslan & Salahuddin" to listOf(
            "Alparslan - Season 2" to "alparslan-season-2-in-urdu-subtitles",
            "Alparslan - Season 1" to "alparslan-season-1-in-urdu-subtitles",
            "Selahaddin Eyyubi - Season 2" to "selahaddin-eyyubi-season-2-in-urdu-subtitles",
        ),
        "More Series" to listOf(
            "Sevdan Bir Ates" to "sevdan-bir-ates-in-urdu-subtitles",
            "Tasacak Bu Deniz" to "tasacak-bu-deniz-urdu-subtitles-ishq-ki-aag",
            "Ask ve Taht" to "ask-ve-taht-in-urdu-subtitles-by-makkitv",
            "Imam Ghazali" to "imam-ghazali-series-in-urdu-subtitles",
            "Kizil Goncalar" to "kizil-goncalar-in-urdu-subtitles",
            "Dokuz Oguz" to "dokuz-oguz-urdu-subtitles-by-makkitv",
            "Filinta Mustafa" to "filinta-mustafa-in-urdu-subtitles",
            "Halka" to "halka-series-with-urdu-subtitiles",
            "Isimsizler" to "isimsizler-in-urdu-subtitles",
            "Mavera" to "mavera-series-in-urdu-subtitles",
            "Milat - Season 1" to "milat-season-1-in-urdu-subtitles",
            "Ogretmen" to "ogretmen-series-with-urdu-subtitles",
            "Seddulbahir" to "seddulbahir-in-urdu-subtitles-makkitv",
            "Sipahi" to "sipahi-in-urdu-subtitles-by-makkitv",
            "Tozkoparan - Season 2" to "tozkoparan-season-2-in-urdu-subtitle",
            "Tozkoparan - Season 1" to "tozkoparan-season-1-in-urdu-subtitle",
            "Badr Bin Mughira" to "badr-bin-mughira",
            "Turkish Movies" to "turkish-movies",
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
        "about-us", "about", "contact-us", "contact", "privacy-policy", "disclaimer", "dmca",
        "terms-and-conditions", "sample-page", "wp-login.php"
    )

    private val nonSeriesCategories = setOf("blog", "blogging", "uncategorized")

    // theme chrome + sidebars (they list unrelated "Recent Posts")
    private val noiseSelector =
        ".site-header, #site-navigation, .main-navigation, nav, .site-footer, #footer-widgets, " +
                "aside, .sidebar, #right-sidebar, #left-sidebar, .widget, .comments-area, #comments"

    private val posterCache = ConcurrentHashMap<String, String>()

    private fun normalize(url: String): String {
        val u = url.substringBefore('#').substringBefore('?')
        return if (u.endsWith("/")) u else "$u/"
    }

    private fun categoryUrl(slug: String) = "$mainUrl/category/$slug/"
    private fun slugOf(url: String) = url.trimEnd('/').substringAfterLast('/')

    /** a post/page url = same host, exactly one path segment, not a utility page */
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

    /** "Teşkilat Season 7 Episode 195 with Urdu Subtitles" -> "Teşkilat Season 7 Episode 195" */
    private fun cleanTitle(raw: String): String =
        raw.replace(Regex("""(?i)\s*[-–|:&]?\s*(?:with\s+|in\s+)?urdu\s*sub(?:title)?s?.*$"""), "")
            .replace(Regex("""(?i)\s*[-–|:]\s*(?:recap|story|viewing guide).*$"""), "")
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

    /**
     * Episode posts in the MAIN list of a category / search page.
     * @param categorySlug when given, posts WordPress tags with another category are dropped.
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
                if (!isPostUrl(href)) continue

                var title = a.text().trim()
                if (title.length > 130 || junkTitleRegex.containsMatchIn(title)) title = ""

                val poster = a.imgUrl() ?: if (bodyIsRoot) null else root.imgUrl()
                val prev = map[href]
                val best = listOfNotNull(prev?.title, title).firstOrNull { it.isNotBlank() } ?: ""
                map[href] = Post(href, best, prev?.poster ?: poster)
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
            // "Recent Posts" on the home page (this is where the newest episodes are listed)
            val doc = app.get(mainUrl).document
            val map = LinkedHashMap<String, Post>()
            for (a in doc.select("a[href]")) {
                val href = normalize(fixUrl(a.attr("href")))
                if (!isPostUrl(href)) continue
                val text = a.text().trim()
                if (!href.contains("episode", true) && !episodeRegex.containsMatchIn(text)) continue

                val title = text.takeIf { it.isNotBlank() && it.length <= 130 }
                val prev = map[href]
                val best = listOfNotNull(prev?.title, title).firstOrNull { it.isNotBlank() } ?: ""
                map[href] = Post(href, best, prev?.poster ?: a.imgUrl())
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

    private fun knownTitle(slug: String): String? =
        groups.flatMap { it.second }.firstOrNull { it.second == slug }?.first

    override suspend fun load(url: String): LoadResponse? {
        val clean = normalize(url)

        // 1) a series season (category) -> its episodes
        if (clean.contains("/category/")) {
            val slug = slugOf(clean)
            val title = knownTitle(slug)
                ?: app.get(clean).document.selectFirst("h1")?.text()?.trim()
                ?: slugToTitle(clean)
            return buildSeries(clean, title, null, null)
        }

        // 2) an episode (or a series landing page) -> work out the category
        val doc = app.get(clean).document
        val pageTitle = doc.selectFirst("h1")?.text()?.trim() ?: slugToTitle(clean)
        val poster = fixUrlNull(doc.selectFirst("meta[property=og:image]")?.attr("content"))
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")

        // the "Categories ..." line under the post (NOT the sidebar list)
        val article = doc.selectFirst("article")
        val catLinks = (article?.select(".cat-links a[href*='/category/'], a[rel~=category][href*='/category/']")
            ?: emptyList<Element>())
        var catSlug: String? = catLinks
            .map { slugOf(normalize(fixUrl(it.attr("href")))) }
            .firstOrNull { it !in nonSeriesCategories }

        // WordPress also puts "category-<slug>" on the article's CSS classes
        if (catSlug == null) {
            catSlug = article?.classNames()
                ?.firstOrNull { it.startsWith("category-") && it.removePrefix("category-") !in nonSeriesCategories }
                ?.removePrefix("category-")
        }

        if (catSlug != null) {
            val catUrl = categoryUrl(catSlug)
            val title = knownTitle(catSlug)
                ?: catLinks.firstOrNull { slugOf(normalize(fixUrl(it.attr("href")))) == catSlug }
                    ?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: slugToTitle(catUrl)
            return buildSeries(catUrl, title, clean to Post(clean, pageTitle, poster), plot)
        }

        // 3) a series landing page: it lists its episodes itself
        doc.select(noiseSelector).remove()
        val scope: Element = doc.selectFirst(".entry-content") ?: doc.body()
        val listed = LinkedHashMap<String, Post>()
        for (a in scope.select("a[href]")) {
            val href = normalize(fixUrl(a.attr("href")))
            if (!isPostUrl(href) || href == clean) continue
            if (!href.contains("episode", true) && !episodeRegex.containsMatchIn(a.text())) continue
            listed.putIfAbsent(href, Post(href, a.text().trim().ifBlank { slugToTitle(href) }, null))
        }
        if (listed.isNotEmpty()) {
            val episodes = listed.values.map { it.toEpisode() }
                .sortedWith(compareBy<Episode> { it.episode ?: Int.MAX_VALUE })
            return newTvSeriesLoadResponse(cleanTitle(pageTitle), clean, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.plot = plot
            }
        }

        // 4) last resort: just this page as one episode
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
        // Scan the raw page for video hosts (the host changes between episodes) and resolve them.
        val html = app.get(data, referer = mainUrl).text
        return LinkScraper.resolve(
            pageUrl = data,
            html = html,
            ownHosts = listOf("makkitv.com", "makkitv.studio"),
            label = "Server",
            subtitleCallback = subtitleCallback,
            callback = callback
        )
    }
}

package com.microtv

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.nodes.Element
import java.net.URLEncoder

class MicroTVProvider : MainAPI() {
    override var mainUrl = "https://microtv.cv"
    override var name = "MicroTV"
    override val hasMainPage = true
    override var lang = "hi"
    override val supportedTypes = setOf(TvType.TvSeries, TvType.Movie)

    override val mainPage = mainPageOf(
        "$mainUrl/" to "Latest Releases",
        "$mainUrl/trending/" to "Trending",
        "$mainUrl/series/" to "Series",
        "$mainUrl/movies/" to "Movies"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) request.data else "${request.data.trimEnd('/')}/page/$page/"
        val document = app.get(url).document
        val items = document.select("article, .item, .post, .movie-item, .card").mapNotNull {
            it.toSearchResult()
        }
        return newHomePageResponse(
            list = HomePageList(
                name = request.name,
                list = items,
                isHorizontalImages = false
            ),
            hasNext = items.isNotEmpty()
        )
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val anchor = this.selectFirst("a[href]") ?: return null
        val href = fixUrl(anchor.attr("href"))
        if (href.isBlank() || href == mainUrl || href == "$mainUrl/") return null

        val title = this.selectFirst("h2, h3, .title, .entry-title")?.text()?.trim()
            ?: anchor.attr("title").trim().ifBlank { anchor.text().trim() }
        if (title.isBlank()) return null

        val img = this.selectFirst("img")
        val posterUrl = fixUrlNull(
            img?.attr("data-src")?.ifBlank { null }
                ?: img?.attr("data-lazy-src")?.ifBlank { null }
                ?: img?.attr("src")
        )

        return newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
            this.posterUrl = posterUrl
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val document = app.get("$mainUrl/?s=$encoded").document
        return document.select("article, .item, .post, .movie-item, .card").mapNotNull {
            it.toSearchResult()
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url).document
        val title = document.selectFirst("h1, .entry-title, .title")?.text()?.trim() ?: return null
        val poster = fixUrlNull(
            document.selectFirst("meta[property=og:image]")?.attr("content")
                ?: document.selectFirst(".poster img, article img")?.attr("src")
        )
        val plot = document.selectFirst("meta[property=og:description]")?.attr("content")
            ?: document.selectFirst(".description, .entry-content p")?.text()?.trim()

        val episodeElements = document.select("a[href*=/episode/], .episodes a, .episodios a, .episode-list a")
        if (episodeElements.isNotEmpty()) {
            val episodes = episodeElements.mapIndexedNotNull { index, ep ->
                val epHref = fixUrl(ep.attr("href"))
                if (epHref.isBlank()) return@mapIndexedNotNull null
                val epName = ep.text().trim().ifBlank { "Episode ${index + 1}" }
                newEpisode(epHref) {
                    this.name = epName
                    this.episode = index + 1
                }
            }.distinctBy { it.data }

            return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.plot = plot
            }
        }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.plot = plot
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(data).document
        var found = false

        // 1. Check embedded iframes
        document.select("iframe[src]").forEach { iframe ->
            val src = fixUrl(iframe.attr("src"))
            if (src.isNotBlank()) {
                if (loadExtractor(src, data, subtitleCallback, callback)) {
                    found = true
                }
            }
        }

        // 2. Check direct <video> / <source> tags or inline m3u8/mp4 links
        document.select("video source[src], video[src]").forEach { source ->
            val videoUrl = fixUrl(source.attr("src"))
            if (videoUrl.isNotBlank()) {
                callback.invoke(
                    newExtractorLink(
                        source = name,
                        name = name,
                        url = videoUrl
                    ) {
                        this.referer = data
                        this.quality = Qualities.Unknown.value
                    }
                )
                found = true
            }
        }

        val html = document.html()
        val mediaRegex = Regex("""https?://[^\s"'<>]+\.(?:m3u8|mp4)(?:\?[^\s"'<>]*)?""")
        mediaRegex.findAll(html).map { it.value }.distinct().forEach { streamUrl ->
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = name,
                    url = streamUrl
                ) {
                    this.referer = data
                    this.quality = Qualities.Unknown.value
                }
            )
            found = true
        }

        return found
    }
}

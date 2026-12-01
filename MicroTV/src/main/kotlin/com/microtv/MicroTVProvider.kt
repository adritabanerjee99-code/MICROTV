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
        "$mainUrl/post/" to "All Short Dramas"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) request.data else "${request.data}?page=$page"
        val document = app.get(url).document
        val items = document.select("div.post-grid div.post-card").mapNotNull {
            it.toSearchResult()
        }
        val hasNext = document.selectFirst("div.pagination a:contains(Next)") != null
        return newHomePageResponse(
            list = HomePageList(
                name = request.name,
                list = items,
                isHorizontalImages = false
            ),
            hasNext = hasNext
        )
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val anchor = this.selectFirst("a[href]") ?: return null
        val href = fixUrl(anchor.attr("href"))
        if (href.isBlank()) return null

        val rawTitle = this.selectFirst("h3")?.text()?.trim()
            ?: this.selectFirst("img")?.attr("alt")?.trim()
            ?: return null
        val title = rawTitle.removeSuffix("Full Episode").trim().ifBlank { rawTitle }

        val posterUrl = fixUrlNull(this.selectFirst("img")?.attr("src"))

        return newMovieSearchResponse(title, href, TvType.Movie) {
            this.posterUrl = posterUrl
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val document = app.get("$mainUrl/post/?search=$encoded").document
        return document.select("div.post-grid div.post-card").mapNotNull {
            it.toSearchResult()
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url).document
        val rawTitle = document.selectFirst("h1, h2, h3, .post-title")?.text()?.trim()
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: return null
        val title = rawTitle.removeSuffix("Full Episode").trim().ifBlank { rawTitle }

        val poster = fixUrlNull(
            document.selectFirst("meta[property=og:image]")?.attr("content")
                ?: document.selectFirst(".post-detail img, .container img")?.attr("src")
        )
        val plot = document.selectFirst("meta[property=og:description]")?.attr("content")
            ?: document.selectFirst(".description, .post-content p")?.text()?.trim()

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

        // 1. Check direct video/m3u8/mp4 links or iframes on the post page
        document.select("iframe[src]").forEach { iframe ->
            val src = fixUrl(iframe.attr("src"))
            if (src.isNotBlank() && loadExtractor(src, data, subtitleCallback, callback)) {
                found = true
            }
        }

        document.select("video source[src], video[src]").forEach { source ->
            val videoUrl = fixUrl(source.attr("src"))
            if (videoUrl.isNotBlank()) {
                callback.invoke(
                    newExtractorLink(source = name, name = name, url = videoUrl) {
                        this.referer = data
                        this.quality = Qualities.Unknown.value
                    }
                )
                found = true
            }
        }

        // 2. Follow link.microtv.cv download links if present
        val downloadLinks = document.select("a[href*=link.microtv.cv], a[href*=download.php]")
            .map { fixUrl(it.attr("href")) }
            .distinct()

        for (dlUrl in downloadLinks) {
            val formFields = listOf(
                "fast_cloud_r2_download" to "FSL Server",
                "xcloud_download" to "XCloud Server",
                "download" to "Direct Server"
            )
            for ((fieldName, serverLabel) in formFields) {
                try {
                    val res = app.post(
                        dlUrl,
                        data = mapOf(fieldName to "1"),
                        referer = dlUrl,
                        allowRedirects = false
                    )
                    val location = res.headers["location"]
                    if (!location.isNullOrBlank() && location.startsWith("http")) {
                        callback.invoke(
                            newExtractorLink(
                                source = name,
                                name = "$name - $serverLabel",
                                url = location
                            ) {
                                this.referer = dlUrl
                                this.quality = Qualities.P1080.value
                            }
                        )
                        found = true
                    } else {
                        val redirectMatch = Regex("""window\.location\.href\s*=\s*["']([^"']+)["']""")
                            .find(res.text)?.groupValues?.getOrNull(1)
                        if (!redirectMatch.isNullOrBlank() && redirectMatch.startsWith("http")) {
                            callback.invoke(
                                newExtractorLink(
                                    source = name,
                                    name = "$name - $serverLabel",
                                    url = redirectMatch
                                ) {
                                    this.referer = dlUrl
                                    this.quality = Qualities.P1080.value
                                }
                            )
                            found = true
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }

        // 3. Fallback regex scan for any raw .m3u8 / .mp4 / .mkv stream URLs in HTML
        val mediaRegex = Regex("""https?://[^\s"'<>]+\.(?:m3u8|mp4|mkv)(?:\?[^\s"'<>]*)?""")
        mediaRegex.findAll(document.html()).map { it.value }.distinct().forEach { streamUrl ->
            callback.invoke(
                newExtractorLink(source = name, name = name, url = streamUrl) {
                    this.referer = data
                    this.quality = Qualities.Unknown.value
                }
            )
            found = true
        }

        return found
    }
}

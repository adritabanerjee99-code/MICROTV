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
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    override val mainPage = mainPageOf(
        "$mainUrl/post/?page=" to "Latest Short Dramas"
    )

    private fun Element.toSearchResult(): SearchResponse? {
        val a = selectFirst("a[href]") ?: return null
        val href = fixUrl(a.attr("href"))
        val title = selectFirst("h3")?.text()?.trim() ?: return null
        val poster = selectFirst("img")?.attr("src")?.let { fixUrlNull(it) }
        return newMovieSearchResponse(title, href, TvType.Movie) {
            this.posterUrl = poster
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val doc = app.get(request.data + page).document
        val items = doc.select("div.post-grid div.post-card").mapNotNull { it.toSearchResult() }
        return newHomePageResponse(
            list = HomePageList(request.name, items),
            hasNext = doc.selectFirst("div.pagination a:contains(Next)") != null
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val doc = app.get("$mainUrl/post/?search=$encoded").document
        return doc.select("div.post-grid div.post-card").mapNotNull { it.toSearchResult() }
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url).document
        val title = doc.selectFirst("div.post-container h1")?.text()?.trim() ?: "MicroTV"
        val poster = doc.selectFirst("img.featured-poster")?.attr("src")?.let { fixUrlNull(it) }
        val tags = doc.select("div.tags-list a.tag")
            .map { it.text().removePrefix("#").trim() }
            .filter { it.isNotEmpty() }
            .take(8)
        val downloadUrl = doc.selectFirst("a.download-btn")?.attr("href")?.let { fixUrl(it) } ?: url

        return newMovieLoadResponse(title, url, TvType.Movie, downloadUrl) {
            this.posterUrl = poster
            this.tags = tags
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var found = false

        // 1) Try direct FSL (Cloudflare R2) link
        val fslRes = app.post(
            data,
            data = mapOf("fast_cloud_r2_download" to "1"),
            referer = data,
            allowRedirects = false
        )
        val fslLocation = fslRes.headers["location"] ?: fslRes.headers["Location"]
        if (!fslLocation.isNullOrBlank()) {
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "MicroTV FSL",
                    url = fslLocation
                ) {
                    this.quality = Qualities.P1080.value
                }
            )
            found = true
        }

        // 2) Fallback mirrors (Gofile, XCloud, Filepress)
        for (param in listOf("pdlink_download", "xcloud_download", "filepress_download")) {
            val res = app.post(
                data,
                data = mapOf(param to "1"),
                referer = data,
                allowRedirects = false
            )
            val loc = res.headers["location"] ?: res.headers["Location"]
            if (!loc.isNullOrBlank()) {
                if (loadExtractor(loc, data, subtitleCallback, callback)) {
                    found = true
                }
            }
        }

        return found
    }
}

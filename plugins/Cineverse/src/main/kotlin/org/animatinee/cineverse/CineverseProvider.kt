// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.cineverse

import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import java.net.URI
import java.net.URISyntaxException

internal enum class CineverseBrand(val displayName: String, val baseUrl: String) {
    RETROCRUSH("RetroCrush", "https://www.retrocrush.tv"),
    MIDNIGHT_PULP("Midnight Pulp", "https://www.midnightpulp.com"),
}

internal data class CineversePage(val titles: List<CineverseTitle>, val hasNext: Boolean)

internal data class CineverseTitle(
    val url: String,
    val name: String,
    val series: Boolean,
    val posterUrl: String? = null,
    val backgroundUrl: String? = null,
    val anime: Boolean = false,
) {
    val type: TvType get() = when {
        anime && series -> TvType.Anime
        anime -> TvType.AnimeMovie
        series -> TvType.TvSeries
        else -> TvType.Movie
    }
}

internal data class CineverseDetails(
    val title: CineverseTitle,
    val description: String? = null,
    val year: Int? = null,
    val durationMinutes: Int? = null,
    val genres: List<String> = emptyList(),
    val contentRating: String? = null,
    val episodes: List<CineverseEpisode> = emptyList(),
)

internal data class CineverseEpisode(
    val id: String, val name: String,
    val season: Int? = null, val number: Int? = null,
    val description: String? = null, val posterUrl: String? = null, val durationMinutes: Int? = null,
)

internal interface CineverseCatalog {
    suspend fun shelfPage(page: Int): CineversePage
    suspend fun search(query: String): List<CineverseTitle>
    suspend fun lookup(detailUrl: String): CineverseDetails?
}

internal class CineverseProvider(
    private val brand: CineverseBrand,
    private val catalog: CineverseCatalog,
) : MainAPI() {
    override var name = brand.displayName
    override var mainUrl = brand.baseUrl
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime, TvType.AnimeMovie)
    override val hasMainPage = true
    override val mainPage = mainPageOf("catalog" to "Catalog preview (website playback)")
    override val hasDownloadSupport = false
    override val hasChromecastSupport = false

    private val host = URI(brand.baseUrl).host
    private val detailPath = Regex("""/details/[A-Za-z0-9_-]+/[^/]+/?""")

    private fun validTitleUrl(url: String): Boolean {
        val uri = try { URI(url) } catch (_: URISyntaxException) { return false }
        return uri.scheme.equals("https", true) && uri.host.equals(host, true) &&
            (uri.port == -1 || uri.port == 443) && uri.rawUserInfo == null && uri.rawFragment == null && uri.rawQuery == null &&
            detailPath.matches(uri.rawPath.orEmpty()) && detailPath.matches(uri.path.orEmpty()) &&
            uri.path.split('/').none { it == "." || it == ".." || '\\' in it }
    }

    private fun card(title: CineverseTitle): SearchResponse? {
        if (title.name.isBlank() || !validTitleUrl(title.url)) return null
        val type = title.type
        val result = when (type) {
            TvType.Anime, TvType.AnimeMovie -> newAnimeSearchResponse(title.name, title.url, type, fix = false)
            TvType.TvSeries -> newTvSeriesSearchResponse(title.name, title.url, type, fix = false)
            else -> newMovieSearchResponse(title.name, title.url, type, fix = false)
        }
        result.posterUrl = title.posterUrl ?: title.backgroundUrl
        return result
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val result = catalog.shelfPage(page)
        val titles = result.titles.mapNotNull(::card).distinctBy { it.url }
        if (page == 1 && titles.isEmpty() && !result.hasNext) {
            throw ErrorLoadingException("$name returned no on-demand titles.")
        }
        return newHomePageResponse(request, titles, hasNext = result.hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val term = query.trim()
        if (term.isEmpty()) return emptyList()
        return catalog.search(term).mapNotNull(::card).distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse {
        if (!validTitleUrl(url)) throw ErrorLoadingException("Invalid $name title link.")
        val details = catalog.lookup(url) ?: throw ErrorLoadingException("This title is unavailable on $name.")
        val title = details.title
        val response = if (title.series) {
            val episodes = details.episodes.map { item ->
                // The fragment is an app-local bookmark, never a CDN URL or playback credential.
                newEpisode("$url#episode=${item.id}", initializer = {
                    name = item.name
                    season = item.season
                    episode = item.number
                    posterUrl = item.posterUrl ?: title.backgroundUrl ?: title.posterUrl
                    description = item.description
                    runTime = item.durationMinutes
                }, fix = false)
            }
            newTvSeriesLoadResponse(title.name, url, title.type, episodes)
        } else {
            newMovieLoadResponse(title.name, url, title.type, dataUrl = url)
        }
        response.posterUrl = title.posterUrl ?: title.backgroundUrl
        response.backgroundPosterUrl = title.backgroundUrl
        response.plot = details.description
        response.year = details.year
        response.duration = details.durationMinutes
        response.tags = details.genres
        response.contentRating = details.contentRating
        return response
    }

    override suspend fun loadLinks(
        data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit,
    ): Boolean = throw ErrorLoadingException("This is a catalog preview. For playback options, visit the $name website.")
}

// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.addDubStatus
import com.lagradost.cloudstream3.addEpisodes
import com.lagradost.cloudstream3.newAnimeLoadResponse
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

// Keep the same client identity from the guest player request through MP4 startup and seeking.
private const val GUEST_USER_AGENT = "AniMatinee-AniWave/1.0 (CloudStream)"

internal class AniWaveProvider(get: suspend (String) -> String = ::aniWaveGuestPage) : MainAPI() {
    override var name = "AniWave"
    override var mainUrl = "https://aniwave.si"
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)
    override val hasMainPage = true
    override val mainPage = AniWaveShelf.entries.map { MainPageData(name = it.label, data = it.data) }
    override val hasDownloadSupport = false
    override val hasChromecastSupport = false

    private val catalog = AniWaveCatalog(mainUrl, get)
    private val playback = AniWavePlayback(get)

    private val AniWaveKind.tvType: TvType
        get() = when (this) {
            AniWaveKind.ANIME -> TvType.Anime
            AniWaveKind.MOVIE -> TvType.AnimeMovie
            AniWaveKind.OVA -> TvType.OVA
        }

    private fun card(item: AniWaveCard) =
        newAnimeSearchResponse(item.title, item.url, item.kind.tvType, fix = false) {
            posterUrl = item.poster
            item.dubbed?.let { addDubStatus(it) }
        }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val shelf = AniWaveShelf.entries.firstOrNull { it.data == request.data }
            ?: throw ErrorLoadingException("This AniWave category is unavailable.")
        val result = catalog.home(page, shelf)
        if (page == 1 && result.cards.isEmpty()) {
            if (shelf == AniWaveShelf.LATEST) {
                throw ErrorLoadingException("AniWave returned no titles for this connection.")
            }
            return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
        }
        return newHomePageResponse(request, result.cards.map(::card), hasNext = result.hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        return catalog.search(query.trim()).map(::card)
    }

    override suspend fun load(url: String): LoadResponse {
        val detail = catalog.detail(url) ?: throw ErrorLoadingException("This AniWave title is unavailable.")
        val item = detail.card
        val type = item.kind.tvType
        val response = if (type == TvType.AnimeMovie && detail.episodes.size <= 1) {
            newMovieLoadResponse(item.title, item.url, type, dataUrl = detail.episodes.singleOrNull()?.url.orEmpty())
        } else {
            newAnimeLoadResponse(item.title, item.url, type) {
                for ((dubbed, episodes) in detail.episodes.groupBy { it.dubbed }) {
                    val status = when (dubbed) {
                        true -> DubStatus.Dubbed
                        false -> DubStatus.Subbed
                        null -> DubStatus.None
                    }
                    addEpisodes(status, episodes.map { ep ->
                        newEpisode(ep.url, initializer = {
                            name = ep.title
                            episode = ep.number
                            posterUrl = ep.poster ?: item.poster
                        }, fix = false)
                    })
                }
            }
        }
        response.posterUrl = item.poster
        response.plot = if (detail.episodes.isEmpty()) {
            val notice = "AniWave has no episode links for this edition."
            detail.plot?.let { "$notice\n\n$it" } ?: notice
        } else detail.plot
        response.tags = detail.tags
        response.year = detail.year
        response.duration = detail.durationMinutes
        return response
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        if (isCasting) return false
        val streams = playback.resolve(data)
        if (streams.isEmpty()) throw ErrorLoadingException("No supported guest player is available for this AniWave episode.")
        for (stream in streams) {
            val displayName = stream.server?.let { "$name · $it" } ?: name
            callback(newExtractorLink(name, displayName, stream.url, ExtractorLinkType.VIDEO) {
                headers = mapOf("User-Agent" to GUEST_USER_AGENT)
                stream.height?.let { quality = it }
            })
        }
        return true
    }
}

private val guestHttp by lazy {
    OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).followRedirects(false).build()
}

internal suspend fun aniWaveGuestPage(url: String): String = withContext(Dispatchers.IO) {
    try {
        val request = Request.Builder().url(url).header("User-Agent", GUEST_USER_AGENT).build()
        guestHttp.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw ErrorLoadingException("AniWave returned HTTP ${response.code}.")
            response.body.string()
        }
    } catch (_: IOException) {
        throw ErrorLoadingException("Unable to reach the AniWave catalog or player.")
    }
}

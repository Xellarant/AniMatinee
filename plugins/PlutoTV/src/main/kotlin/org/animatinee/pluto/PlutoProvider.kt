/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * VOD provider adapted from PlutoTV/src/main/kotlin/com/bnyro/PlutoTV.kt
 * by Bnyro, https://github.com/Bnyro/GermanProviders at
 * 2589f45f9cace1e01ac53d82a825a1a8d400b070.
 */
package org.animatinee.pluto

import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageList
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
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor

// An app-local bookmark. Only Pluto identifiers are persisted; the fragment is
// never sent to the service. Display language, slugs and catalog shelves can change.
private const val BOOKMARK_PREFIX = "https://pluto.tv/#animatinee-vod/"
private val bookmarkPattern = Regex("""(movie|series)/([A-Za-z0-9_-]{1,128})(?:/episode/([A-Za-z0-9_-]{1,128}))?""")
private val animeLabel = Regex("""\banime\b""", RegexOption.IGNORE_CASE)
private val englishEdition = Regex("""(?:\(English Dub(?:bed)?\)|\[English-Language Version\])\s*$""", RegexOption.IGNORE_CASE)

private data class Bookmark(val type: String, val titleId: String, val episodeId: String? = null) {
    val url: String
        get() = "$BOOKMARK_PREFIX$type/$titleId" + (episodeId?.let { "/episode/$it" } ?: "")

    companion object {
        fun parse(url: String): Bookmark {
            val match = if (url.startsWith(BOOKMARK_PREFIX)) {
                bookmarkPattern.matchEntire(url.removePrefix(BOOKMARK_PREFIX))
            } else null
            val (type, titleId, episode) = match?.destructured
                ?: throw ErrorLoadingException("Invalid Pluto TV bookmark.")
            if (type == "movie" && episode.isNotEmpty()) throw ErrorLoadingException("Invalid Pluto TV movie bookmark.")
            return Bookmark(type, titleId, episode.ifEmpty { null })
        }
    }
}

private class Catalog(
    val shelves: List<PlutoCategory>,
    initialAnimeIds: Set<String>,
    val fetchedAtNanos: Long,
) {
    @Volatile var animeIds = initialAnimeIds
        private set
    private val homeLock = Mutex()
    private var homeShelves: List<PlutoCategory>? = null

    private fun englishEditions(): List<PlutoTitle> = shelves.asSequence().flatMap { it.items }.filter {
        englishEdition.containsMatchIn(it.name) && (it.id in animeIds || animeLabel.containsMatchIn(it.genre.orEmpty()))
    }.toList()

    suspend fun home(client: PlutoClient): List<PlutoCategory> = homeLock.withLock {
        homeShelves?.let { return@withLock it }
        val existing = shelves.firstOrNull { it.name.equals(ENGLISH_ANIME_CATEGORY, ignoreCase = true) }
        val curated = existing ?: try {
            withTimeoutOrNull(8_000) { client.englishAnimeShelf() }
        } catch (_: IOException) {
            null
        }
        // Edition names and Pluto's own shelf identify English audio at catalog
        // level. The player still gets its actual tracks from the selected HLS master.
        val english = curated?.takeIf { it.items.isNotEmpty() } ?: PlutoCategory("Anime in English", englishEditions())
        val result = if (english.items.isEmpty()) shelves else {
            animeIds = animeIds + english.items.map { it.id }
            listOf(english) + shelves.filterNot { it === existing }
        }
        result.also { homeShelves = it }
    }
}

internal class PlutoProvider(
    private val client: PlutoClient = PlutoClient(),
    private val hls: PlutoHls = PlutoHls(),
) : MainAPI() {
    override var name = "Pluto TV"
    override var mainUrl = "https://pluto.tv"
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.AnimeMovie, TvType.Anime)
    override val hasMainPage = true
    override val mainPage = mainPageOf("vod" to "On demand")
    override val hasDownloadSupport = false
    override val hasChromecastSupport = false

    private val catalogLock = Mutex()
    @Volatile private var cachedCatalog: Catalog? = null

    private suspend fun catalog(): Catalog = catalogLock.withLock {
        cachedCatalog?.let {
            if (System.nanoTime() - it.fetchedAtNanos < TimeUnit.MINUTES.toNanos(5)) return@withLock it
        }
        val shelves = client.categories().filter { it.items.isNotEmpty() }
        if (shelves.isEmpty()) throw ErrorLoadingException("Pluto TV returned no on-demand categories for this connection.")
        val (anime, other) = shelves.partition { animeLabel.containsMatchIn(it.name) }
        val animeIds = anime.flatMap { shelf -> shelf.items.map { it.id } }.toSet()
        Catalog(anime + other, animeIds, System.nanoTime()).also { cachedCatalog = it }
    }

    // Search/details can arrive before the home screen. Use the same shelf
    // evidence there, while allowing the item itself to load if browsing fails.
    private suspend fun animeIdsFor(titles: List<PlutoTitle>): Set<String> {
        if (titles.all { animeLabel.containsMatchIn(it.genre.orEmpty()) }) return emptySet()
        return try {
            catalog().animeIds
        } catch (_: IOException) {
            cachedCatalog?.animeIds.orEmpty()
        } catch (_: ErrorLoadingException) {
            cachedCatalog?.animeIds.orEmpty()
        }
    }

    private fun PlutoTitle.mediaType(animeIds: Set<String>): TvType {
        val anime = id in animeIds || animeLabel.containsMatchIn(genre.orEmpty())
        return when (type) {
            "movie" -> if (anime) TvType.AnimeMovie else TvType.Movie
            "series" -> if (anime) TvType.Anime else TvType.TvSeries
            else -> throw ErrorLoadingException("Unsupported Pluto TV item type.")
        }
    }

    private fun searchResult(title: PlutoTitle, animeIds: Set<String>): SearchResponse {
        val type = title.mediaType(animeIds)
        val url = Bookmark(title.type, title.id).url
        val result = when (type) {
            TvType.Anime, TvType.AnimeMovie -> newAnimeSearchResponse(title.name, url, type, fix = false)
            TvType.Movie -> newMovieSearchResponse(title.name, url, type, fix = false)
            else -> newTvSeriesSearchResponse(title.name, url, type, fix = false)
        }
        result.posterUrl = title.posterUrl
        return result
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
        val catalog = catalog()
        val shelves = catalog.home(client).map { shelf ->
            HomePageList(shelf.name, shelf.items.distinctBy { it.id }.map { searchResult(it, catalog.animeIds) })
        }
        return newHomePageResponse(shelves, hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val titles = client.search(query.trim())
        val animeIds = animeIdsFor(titles)
        return titles.map { searchResult(it, animeIds) }
    }

    override suspend fun load(url: String): LoadResponse {
        val ref = Bookmark.parse(url)
        if (ref.episodeId != null) throw ErrorLoadingException("Expected a Pluto TV title bookmark.")
        val title = client.title(ref.titleId)?.takeIf { it.type == ref.type }
            ?: throw ErrorLoadingException("This title is no longer available from Pluto TV on this connection.")
        val type = title.mediaType(animeIdsFor(listOf(title)))
        val result = if (ref.type == "movie") {
            newMovieLoadResponse(title.name, ref.url, type, dataUrl = ref.url) {
                duration = title.durationMinutes
            }
        } else {
            val episodes = client.episodes(ref.titleId).map { item ->
                newEpisode(ref.copy(episodeId = item.id).url, initializer = {
                    name = item.name
                    posterUrl = item.posterUrl ?: title.backgroundPosterUrl ?: title.posterUrl
                    season = item.season
                    episode = item.number
                    description = item.description
                    runTime = item.durationMinutes
                }, fix = false)
            }
            if (episodes.isEmpty()) throw ErrorLoadingException("This Pluto TV series has no available episodes.")
            // Pluto supplies season/episode numbers, but no verified dub/sub grouping.
            newTvSeriesLoadResponse(title.name, ref.url, type, episodes)
        }
        result.posterUrl = title.posterUrl
        result.backgroundPosterUrl = title.backgroundPosterUrl
        result.plot = title.description
        result.tags = listOfNotNull(title.genre)
        return result
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        if (isCasting) return false
        val ref = Bookmark.parse(data)
        if (ref.type == "series" && ref.episodeId == null) throw ErrorLoadingException("Select a Pluto TV episode.")
        val playback = client.playback(ref.titleId, ref.episodeId)
            ?: throw ErrorLoadingException("Pluto TV has no supported on-demand stream for this title.")
        val url = hls.resolve(playback)
        callback(newExtractorLink(name, name, url, ExtractorLinkType.M3U8))
        return true
    }

    override fun getVideoInterceptor(extractorLink: ExtractorLink): Interceptor? = hls.interceptorFor(extractorLink.url)
}

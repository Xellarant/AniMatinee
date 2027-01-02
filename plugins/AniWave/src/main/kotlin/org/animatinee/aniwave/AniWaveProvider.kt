// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.ActorRole
import com.lagradost.cloudstream3.Score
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
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.io.IOException
import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup

// Keep the same client identity from the guest player request through MP4 startup and seeking.
private const val GUEST_USER_AGENT = "AniMatinee-AniWave/1.0 (CloudStream)"
private const val CX_ORIGIN = "https://aniwave.cx"
private val guestCxPlayback = AniWaveCxPlayback()
private val aniListShortcut = Regex("""(?:al|anilist)(?: +|: *)([0-9]+)""", RegexOption.IGNORE_CASE)
private val aniListAnimeLink = Regex(
    """https://anilist\.co/anime/([0-9]+)(?:/[^/?#\s\\]+)?/?""", RegexOption.IGNORE_CASE,
)
private val cxWatchPath = Regex("""/watch/(?:([a-z0-9]+(?:-[a-z0-9]+)*)-)?([1-9][0-9]*)/ep-([1-9][0-9]*)""")
private val videoHeight = Regex("""(?i)\b(\d{3,4})p\b""")

private enum class CxEdition(val key: String, val audioChoices: List<Boolean>) {
    ALL("all", listOf(true, false)), DUB("dub", listOf(true)), SUB("sub", listOf(false));

    companion object {
        fun single(dubbed: Boolean) = if (dubbed) DUB else SUB
    }
}

private data class CxWatch(val id: Int, val number: Int, val title: String, val edition: CxEdition)

private fun cxWatch(value: String): CxWatch? {
    val url = aniWaveUrl(value)?.takeIf { it.host == "aniwave.cx" } ?: return null
    val path = cxWatchPath.matchEntire(url.encodedPath) ?: return null
    val id = path.groupValues[2].toIntOrNull() ?: return null
    val number = path.groupValues[3].toIntOrNull() ?: return null
    val key = url.fragment?.substringBefore('|') ?: CxEdition.ALL.key
    val edition = CxEdition.entries.firstOrNull { it.key == key } ?: return null
    val title = url.fragment?.substringAfter('|', "").orEmpty().ifBlank { path.groupValues[1].replace('-', ' ') }
    return CxWatch(id, number, title, edition)
}

private fun cxEpisodeUrl(card: AniWaveCxCard, number: Int, edition: CxEdition): String {
    // The fragment is local bookmark data. The dated media URL is resolved at play time.
    val watch = card.url.substringBeforeLast("/ep-") + "/ep-$number"
    return checkNotNull(watch.toHttpUrlOrNull()).newBuilder().fragment("${edition.key}|${card.title}").build().toString()
}

private suspend fun <T> available(block: suspend () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

private suspend fun <T> catalogDiagnostics(block: suspend () -> T): T = try {
    block()
} catch (error: AniWaveRequestException) {
    throw ErrorLoadingException(error.message ?: error.failure.message)
} catch (_: IOException) {
    throw ErrorLoadingException(AniWaveFailure.at(AniWaveStage.CATALOG, CX_ORIGIN, AniWaveProblem.INVALID).message)
}

private suspend fun <T> catalogAvailable(block: suspend () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: AniWaveRequestException) {
    throw error
} catch (_: Exception) {
    null
}

private data class AniWaveDiscovery<T>(val value: T?, val failure: AniWaveRequestException?)

private suspend fun <T> discoveryAvailable(block: suspend () -> T): AniWaveDiscovery<T> = try {
    AniWaveDiscovery(block(), null)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: AniWaveRequestException) {
    AniWaveDiscovery(null, error)
} catch (_: Exception) {
    AniWaveDiscovery(null, null)
}

internal class AniWaveProvider(
    private val get: suspend (String) -> String,
    postJson: suspend (String, String) -> String,
    hasCxDub: suspend (Int, Int, String) -> Boolean = guestCxPlayback::hasDub,
    audioCx: (suspend (Int, Int) -> AniWaveCxAudio?)? = null,
    verificationScope: kotlinx.coroutines.CoroutineScope? = null,
    private val resolveCx: suspend (Int, Int, Boolean, String, Int?) -> AniWaveCxOptions = guestCxPlayback::resolve,
) : MainAPI() {
    constructor(get: suspend (String) -> String = ::aniWaveGuestPage) : this(
        get, ::aniWaveGuestJson, audioCx = guestCxPlayback::audioAvailability)
    constructor(verificationScope: kotlinx.coroutines.CoroutineScope,
                get: suspend (String) -> String = ::aniWaveGuestPage) : this(
        get, ::aniWaveGuestJson, audioCx = guestCxPlayback::audioAvailability, verificationScope = verificationScope)
    override var name = "AniWave"
    override var mainUrl = CX_ORIGIN
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)
    override val hasMainPage = true
    override val mainPage = AniWaveCxShelf.entries.map { MainPageData(name = it.label, data = it.data) } +
        AniWaveShelf.entries.filter { it != AniWaveShelf.DUBBED }
            .map { MainPageData(name = it.label, data = it.data) }
    override val hasDownloadSupport = false
    override val hasChromecastSupport = false

    override fun getVideoInterceptor(extractorLink: ExtractorLink): Interceptor? =
        aniWavePlaylistInterceptor(extractorLink)

    private val catalog = AniWaveCatalog("https://aniwave.si", get)
    private val playback = AniWavePlayback(get)
    private val shelfProbe = audioCx?.let { AniWaveDubShelfProbe(it) }
    private val dubShelf = verificationScope?.let { scope -> AniWaveDubShelfVerifier(scope, verify = { card ->
        verifyUnknownDub(card)
    }) }
    private suspend fun verifyUnknownDub(card: AniWaveCxCard): Boolean {
        val detail = cx.detail(card.url)?.takeIf { it.card.id == card.id } ?: return false
        return shelfProbe?.verify(detail) == true
    }
    private val cx = AniWaveCxCatalog(CX_ORIGIN, get, postJson, dubShelf)
    internal fun close() { dubShelf?.close() }
    internal fun descriptionDiagnostics(): List<AniWaveFailure> = cx.descriptionDiagnostics()
    private val streamCatalog = AniWaveStreamCatalog(get)
    private val streamPlayback = AniWaveStreamPlayback()
    private val match = AniWaveDubMatch(cx::search, cx::detail, cx.verifiedTitles)
    private val dubGaps = AniWaveDubGaps(hasCxDub)
    private val audioCatalog = audioCx?.let { AniWaveAudioCatalog(it) }
    private data class StreamMetadataCacheEntry(val expiresAt: Long, val detail: AniWaveCxDetail?)
    private val streamMetadataCache = LinkedHashMap<String, StreamMetadataCacheEntry>(8, 0.75f, true)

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

    private fun cxType(format: String) = when {
        format.equals("MOVIE", ignoreCase = true) -> TvType.AnimeMovie
        format.equals("OVA", ignoreCase = true) ||
            format.equals("ONA", ignoreCase = true) ||
            format.equals("SPECIAL", ignoreCase = true) -> TvType.OVA
        else -> TvType.Anime
    }

    private fun cxCard(
        item: AniWaveCxCard,
        dubOnly: Boolean,
        disambiguate: Boolean = false,
        edition: CxEdition = if (dubOnly) CxEdition.DUB else CxEdition.ALL,
    ): SearchResponse {
        val title = if (disambiguate) "${item.title} (AniWave.cx)" else item.title
        val url = if (edition == CxEdition.ALL) item.url else item.url + "#${edition.key}"
        return newAnimeSearchResponse(title, url, cxType(item.format), fix = false) {
            posterUrl = item.poster
            if (edition == CxEdition.DUB) addDubStatus(true)
        }
    }

    private fun streamType(kind: AniWaveKind) = when (kind) {
        AniWaveKind.MOVIE -> TvType.AnimeMovie
        AniWaveKind.OVA -> TvType.OVA
        AniWaveKind.ANIME -> TvType.Anime
    }

    private fun streamCard(item: AniWaveStreamCard) =
        newAnimeSearchResponse(item.title, item.url, streamType(item.kind), fix = false) {
            posterUrl = item.poster
        }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse =
        catalogDiagnostics { loadHomePage(page, request) }

    private suspend fun loadHomePage(page: Int, request: MainPageRequest): HomePageResponse {
        val cxShelf = AniWaveCxShelf.entries.firstOrNull { it.data == request.data }
        if (cxShelf != null) {
            val result = catalogAvailable { cx.home(page, cxShelf) }
                ?: return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
            if (result.cards.isEmpty()) return newHomePageResponse(emptyList<HomePageList>(), hasNext = result.hasNext)
            return newHomePageResponse(request, result.cards.map { cxCard(it, dubOnly = cxShelf == AniWaveCxShelf.DUBBED) }, hasNext = result.hasNext)
        }
        val shelf = AniWaveShelf.entries.firstOrNull { it.data == request.data }
            ?: throw ErrorLoadingException("This AniWave category is unavailable.")
        val (legacy, stream) = supervisorScope {
            val legacyRequest = shelf.path(page).takeIf(String::isNotEmpty)?.let {
                async { discoveryAvailable { catalog.home(page, shelf) } }
            }
            val streamRequest = streamRoute(shelf)?.let { route ->
                async { discoveryAvailable { streamCatalog.browse(route, page) } }
            }
            legacyRequest?.await() to streamRequest?.await()
        }
        val results = listOfNotNull(legacy, stream)
        val legacyValue = legacy?.value
        val streamValue = stream?.value
        val legacyCards = legacyValue?.cards.orEmpty().map(::card)
        val streamCards = streamValue?.first.orEmpty().map(::streamCard)
        val cards = mergeSearchResponses(streamCards, legacyCards)
        if (cards.isEmpty()) {
            if (results.isNotEmpty() && results.all { it.value == null }) {
                results.firstNotNullOfOrNull { it.failure }?.let { throw it }
            }
            return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
        }
        return newHomePageResponse(
            request,
            cards,
            hasNext = legacyValue?.hasNext == true || streamValue?.second == true,
        )
    }

    override suspend fun search(query: String): List<SearchResponse> = catalogDiagnostics { searchCatalog(query) }

    private suspend fun searchCatalog(query: String): List<SearchResponse> {
        val term = query.trim().takeIf { it.isNotEmpty() } ?: return emptyList()
        // Only the ID crosses catalogs. Never fetch the supplied link or trust its title slug.
        val exact = aniListShortcut.matchEntire(term) ?: aniListAnimeLink.matchEntire(term)
        if (exact != null) {
            val id = exact.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: return emptyList()
            return searchUrl("$CX_ORIGIN/watch/$id/ep-1")
        }
        if (term.toHttpUrlOrNull() != null) return searchUrl(term)
        val genre = AniWaveShelf.fromGenreQuery(term)
        val genreSlug = AniWaveShelf.genreSlug(term)
        if (genreSlug != null || AniWaveShelf.isGenreQuery(term)) {
            if (genreSlug == null) return emptyList()
            val (legacy, stream) = supervisorScope {
                val legacyRequest = async {
                    discoveryAvailable {
                        if (genre != null) catalog.home(1, genre) else catalog.genre(1, genreSlug)
                    }
                }
                val streamRequest = async { discoveryAvailable { streamCatalog.genre(1, genreSlug) } }
                legacyRequest.await() to streamRequest.await()
            }
            val results = listOf(legacy, stream)
            if (results.all { it.value == null }) {
                results.firstNotNullOfOrNull { it.failure }?.let { throw it }
            }
            return mergeSearchResponses(
                stream.value?.first.orEmpty().map(::streamCard),
                legacy.value?.cards.orEmpty().map(::card),
            )
        }
        val archive = AniWaveArchive.entries.filter { it.matches(term) }.mapNotNull { entry ->
            available { catalog.detail(entry.series) }?.takeIf {
                it.card.title == entry.title && it.year == entry.year
            }?.card?.let { card(it) }
        }
        var failureMessage: String? = null
        val newer = available {
            try { cx.search(term) } catch (error: AniWaveRequestException) {
                failureMessage = error.message ?: error.failure.message
                null
            }
        }
        val stream = available { streamCatalog.search(term) }
        val classics = cx.classics.filter { card -> card.aliases.any { it.contains(term, ignoreCase = true) } }
        if (newer == null && stream == null && classics.isEmpty() && archive.isEmpty()) throw ErrorLoadingException(
            failureMessage ?: "Unable to search the AniWave catalog.")
        return mergeSearchResponses(
            stream.orEmpty().map(::streamCard),
            archive + newer.orEmpty().distinctBy { it.id }.map { cxCard(it, false) } +
                classics.map { cxCard(it, false) },
        )
    }

    private fun streamRoute(shelf: AniWaveShelf): String? = when {
        shelf.streamPath != null -> shelf.streamPath
        shelf.genreSlug != null -> "/genre/${shelf.genreSlug}"
        else -> null
    }

    private fun mergeSearchResponses(preferred: List<SearchResponse>, fallback: List<SearchResponse>): List<SearchResponse> {
        // Keep separate seasons or specials that happen to share a display title
        // inside one catalog. Only suppress a fallback card when the preferred
        // catalog has the same visible identity.
        val preferredKeys = preferred.mapNotNull(::searchMergeKey).toSet()
        val seenUrls = mutableSetOf<String>()
        return (preferred.asSequence().map { true to it } + fallback.asSequence().map { false to it })
            .filter { (isPreferred, item) ->
                if (!seenUrls.add(item.url)) return@filter false
                isPreferred || searchMergeKey(item)?.let(preferredKeys::contains) != true
            }
            .map { it.second }
            .toList()
    }

    private fun searchMergeKey(item: SearchResponse): String? {
        val title = normalizeTitle(item.name).takeIf(String::isNotBlank) ?: return null
        return "$title|${item.type}"
    }

    private suspend fun metadataMatch(detail: AniWaveDetail): AniWaveCxDetail? {
        // Metadata is optional, but it is useful even when the legacy page is
        // already complete: it adds recommendations, ratings, content guidance,
        // voice credits, banners, and richer episode previews.
        return available {
            withTimeoutOrNull(8_000) {
                val matched = streamCxMatch(detail.card.title, detail.year, detail.card.kind)
                    ?: return@withTimeoutOrNull null
                available { cx.withDescription(matched) } ?: matched
            }
        }
    }

    private suspend fun searchUrl(value: String): List<SearchResponse> {
        val url = aniWaveUrl(value)?.toString() ?: return emptyList()
        cxWatch(url)?.let { watch ->
            val detail = cx.detail(url.substringBefore('#')) ?: return emptyList()
            return listOf(cxCard(detail.card, watch.edition == CxEdition.DUB, edition = watch.edition))
        }
        streamWatch(url)?.let { watch ->
            val detail = streamMatch(watch)
            val edition = CxEdition.entries.single { it.key == watch.edition }
            return listOf(cxCard(detail.card, edition == CxEdition.DUB, edition = edition))
        }
        if (aniWaveUrl(url)?.host != "aniwave.si") return emptyList()
        val detail = catalog.detail(url) ?: run {
            val original = url.substringBefore('#')
            val path = original.toHttpUrlOrNull()?.encodedPath ?: return emptyList()
            if (siEpisodeNumber(path) == null) return emptyList()
            val page = Jsoup.parse(get(original), original)
            if (!page.matchesSiEpisode(path, null)) return emptyList()
            val parent = match.parentSeries(page) ?: return emptyList()
            catalog.detail(parent.seriesUrl)
        } ?: return emptyList()
        return listOf(card(detail.card))
    }

    override suspend fun load(url: String): LoadResponse = catalogDiagnostics { loadTitle(url) }

    private suspend fun loadTitle(url: String): LoadResponse {
        val canonical = aniWaveUrl(url)?.toString() ?: throw ErrorLoadingException("This AniWave URL is unavailable.")
        cxWatch(canonical)?.let { watch ->
            val detail = cx.detail(canonical.substringBefore('#')) ?: throw ErrorLoadingException("This AniWave.cx title is unavailable.")
            return cxDetail(detail, canonical, watch.edition)
        }
        streamWatch(canonical)?.let { watch ->
            // The stream catalog owns its edition-specific servers. Resolve it
            // before relying on a potentially incomplete cross-catalog match.
            val native = available { streamCatalog.fullDetail(watch) }
            if (native?.episodes?.isNotEmpty() == true) {
                return streamDetail(native, canonical, watch.edition)
            }
            val matched = streamMatch(watch)
            return cxDetail(matched, canonical, CxEdition.entries.single { it.key == watch.edition })
        }
        val detail = catalog.detail(canonical) ?: throw ErrorLoadingException("This AniWave title is unavailable.")
        val item = detail.card
        val type = item.kind.tvType
        val matched = match.series(detail)?.let { candidate ->
            available { cx.withDescription(candidate) } ?: candidate
        }
        val metadata = matched ?: metadataMatch(detail)
        val dubbed = match.edition(detail)
        if (detail.episodes.isEmpty() && matched != null && matched.episodes.isNotEmpty() && dubbed != null) {
            return cxDetail(matched, canonical, CxEdition.single(dubbed)).also {
                val edition = if (dubbed) "English dub" else "Subbed playback"
                it.plot = listOfNotNull("AniWave.cx lists these episodes for the matching edition. $edition availability is checked when you play.", detail.plot ?: matched.plot).joinToString("\n\n")
            }
        }
        val alignedEpisodes = matched?.let { match.alignedEpisodes(detail, it) }.orEmpty()
        val extraDubs = if (dubbed == true && matched != null) {
            dubGaps.additions(detail, matched, alignedEpisodes.mapValues { it.value.number })
        } else emptyList()
        fun bookmark(ep: AniWaveEpisode): String {
            val edition = ep.dubbed?.let { CxEdition.single(it) } ?: return ep.url
            val number = alignedEpisodes[ep.url]?.number ?: return ep.url
            val card = matched?.card ?: return ep.url
            val secondary = cxEpisodeUrl(card, number, edition)
            return ep.url.toHttpUrlOrNull()?.newBuilder()?.fragment("aniwave-${edition.key}=$secondary")?.build()?.toString() ?: ep.url
        }
        val response = if (type == TvType.AnimeMovie && detail.episodes.size <= 1) {
            newMovieLoadResponse(item.title, item.url, type, dataUrl = detail.episodes.singleOrNull()?.let(::bookmark).orEmpty())
        } else {
            newAnimeLoadResponse(item.title, item.url, type) {
                for ((dubbed, episodes) in detail.episodes.groupBy { it.dubbed }) {
                    val status = when (dubbed) {
                        true -> DubStatus.Dubbed
                        false -> DubStatus.Subbed
                        null -> DubStatus.None
                    }
                    val originalEpisodes = episodes.map { ep ->
                        val metadataEpisode = if (matched == null) {
                            metadata?.episodes?.singleOrNull { it.number == ep.number }
                        } else null
                        val episodePreview = alignedEpisodes[ep.url] ?: metadataEpisode
                        newEpisode(bookmark(ep), initializer = {
                            name = ep.title ?: episodePreview?.title
                            episode = ep.number
                            posterUrl = episodePreview?.poster ?: ep.poster ?: item.poster ?: metadata?.card?.poster
                            description = episodePreview?.plot
                        }, fix = false)
                    }
                    if (status == DubStatus.Dubbed && matched != null && extraDubs.isNotEmpty()) {
                        val additions = extraDubs.map { ep -> cxEpisode(matched, ep, CxEdition.DUB) }
                        addEpisodes(status, (originalEpisodes + additions).sortedBy { it.episode })
                    } else addEpisodes(status, originalEpisodes)
                }
            }
        }
        response.posterUrl = item.poster ?: metadata?.card?.poster
        response.backgroundPosterUrl = metadata?.banner
        response.plot = if (detail.episodes.isEmpty()) {
            val notice = "AniWave has no episode links for this edition."
            listOfNotNull(detail.plot ?: metadata?.plot).singleOrNull()?.let { "$notice\n\n$it" } ?: notice
        } else detail.plot ?: metadata?.plot
        response.tags = (detail.tags + metadata?.genres.orEmpty()).distinct()
        response.year = detail.year ?: metadata?.year ?: metadata?.card?.year
        response.duration = detail.durationMinutes ?: metadata?.duration
        if (metadata != null) {
            response.addCredits(metadata, dubbed?.let { CxEdition.single(it) } ?: CxEdition.ALL)
            response.recommendations = recommendationCards(metadata)
        }
        return response
    }

    private fun LoadResponse.addCredits(detail: AniWaveCxDetail, edition: CxEdition) {
        score = detail.rating?.let { Score.from10(it) }
        contentRating = detail.ageRating
        actors = detail.cast.mapNotNull { credit ->
            val voice = when (edition) {
                CxEdition.DUB -> credit.english
                CxEdition.SUB -> credit.japanese
                CxEdition.ALL -> credit.japanese ?: credit.english
            } ?: return@mapNotNull null
            ActorData(credit.character, ActorRole.Main, null, voice)
        }.ifEmpty { null }
    }

    private fun cxEpisode(detail: AniWaveCxDetail, ep: AniWaveCxEpisode, edition: CxEdition) =
        newEpisode(cxEpisodeUrl(detail.card, ep.number, edition), initializer = {
            episode = ep.number
            name = ep.title
            posterUrl = ep.poster ?: detail.card.poster ?: detail.banner
            description = ep.plot
        }, fix = false)

    private suspend fun cxDetail(original: AniWaveCxDetail, url: String, edition: CxEdition): LoadResponse {
        val detail = cx.withDescription(original)
        val requested = cxWatch(url)?.number ?: streamWatch(url)?.number ?: detail.episodes.firstOrNull()?.number ?: 1
        val audio = if (edition == CxEdition.ALL) emptyMap() else
            audioCatalog?.check(detail.card.id, detail.episodes.map { it.number }, requested).orEmpty()
        val episodes = detail.episodes.filter { audio[it.number]?.permits(edition == CxEdition.DUB) != false }
        val omitted = detail.episodes.size - episodes.size
        val item = detail.card
        val type = cxType(item.format)
        val response = if (type == TvType.AnimeMovie && detail.episodes.size <= 1) {
            val ep = episodes.singleOrNull()
            newMovieLoadResponse(item.title, url, type, dataUrl = ep?.let { cxEpisodeUrl(item, it.number, edition) }.orEmpty())
        } else {
            newAnimeLoadResponse(item.title, url, type) {
                // Unchecked editions remain unverified; explicit per-episode absence never becomes a bookmark.
                addEpisodes(DubStatus.None, episodes.map { ep -> cxEpisode(detail, ep, edition) })
            }
        }
        response.posterUrl = item.poster
        response.backgroundPosterUrl = detail.banner
        val audioName = if (edition == CxEdition.DUB) "English dub" else "Subbed audio"
        val notices = listOfNotNull(detail.catalogFallbackNotice,
            "AniWave.cx lists no episodes for this title.".takeIf { detail.episodes.isEmpty() && detail.catalogFallbackNotice == null },
            "$audioName is not listed for episode $requested.".takeIf { audio[requested]?.permits(edition == CxEdition.DUB) == false },
            "$audioName is not listed for any of these episodes. Open the unfiltered title to check other audio options."
                .takeIf { omitted > 0 && episodes.isEmpty() },
            "$omitted episode(s) without $audioName were omitted from this edition.".takeIf { omitted > 0 && episodes.isNotEmpty() },
            "English dub availability is checked when you play an episode.".takeIf {
                edition == CxEdition.DUB && episodes.any { audio[it.number]?.dub == null }
            })
        response.plot = if (notices.isEmpty()) detail.plot else (notices + listOfNotNull(detail.plot)).joinToString("\n\n")
        response.year = detail.year
        response.tags = detail.genres
        response.duration = detail.duration
        response.addCredits(detail, edition)
        response.recommendations = recommendationCards(detail)
        return response
    }

    private suspend fun streamDetail(original: AniWaveStreamDetail, url: String, edition: String): LoadResponse {
        val item = original.card
        val metadata = streamMetadata(original)
        val previews = metadata?.episodes.orEmpty().groupBy { it.number }
        val status = when (edition) {
            "dub" -> DubStatus.Dubbed
            "sub" -> DubStatus.Subbed
            else -> DubStatus.None
        }
        val response = if (item.kind == AniWaveKind.MOVIE && original.episodes.size <= 1) {
            newMovieLoadResponse(
                item.title,
                url,
                streamType(item.kind),
                dataUrl = original.episodes.singleOrNull()?.let { streamEpisodeBookmark(it.url, edition) }.orEmpty(),
            )
        } else {
            newAnimeLoadResponse(item.title, url, streamType(item.kind)) {
                addEpisodes(status, original.episodes.map { ep ->
                    val preview = previews[ep.number]?.singleOrNull()
                    newEpisode(streamEpisodeBookmark(ep.url, edition), initializer = {
                        episode = ep.number
                        name = ep.title ?: preview?.title
                        posterUrl = preview?.poster ?: item.poster ?: metadata?.card?.poster
                        description = preview?.plot
                    }, fix = false)
                })
            }
        }
        response.posterUrl = item.poster ?: metadata?.card?.poster
        response.backgroundPosterUrl = metadata?.banner
        response.plot = metadata?.plot ?: original.plot
        response.year = original.year ?: metadata?.year ?: metadata?.card?.year
        response.tags = (original.tags + metadata?.genres.orEmpty()).distinct()
        response.duration = original.durationMinutes ?: metadata?.duration
        if (metadata != null) {
            response.addCredits(metadata, CxEdition.entries.single { it.key == edition })
            response.recommendations = recommendationCards(metadata)
        }
        return response
    }

    private suspend fun streamMetadata(original: AniWaveStreamDetail): AniWaveCxDetail? {
        streamMetadataCacheEntry(original)?.let { return it.detail }
        val value = streamMetadataValue(original)
        val key = streamMetadataKey(original)
        synchronized(streamMetadataCache) {
            streamMetadataCache[key] = StreamMetadataCacheEntry(
                aniWaveElapsedMillis() + if (value == null) 30_000 else TimeUnit.MINUTES.toMillis(5),
                value,
            )
            if (streamMetadataCache.size > 24) streamMetadataCache.remove(streamMetadataCache.keys.first())
        }
        return value
    }

    private fun streamMetadataKey(original: AniWaveStreamDetail): String =
        listOf(original.card.url, original.card.title, original.year, original.card.kind).joinToString("|")

    private fun streamMetadataCacheEntry(original: AniWaveStreamDetail): StreamMetadataCacheEntry? {
        val key = streamMetadataKey(original)
        synchronized(streamMetadataCache) {
            val cached = streamMetadataCache[key] ?: return null
            if (cached.expiresAt <= aniWaveElapsedMillis()) {
                streamMetadataCache.remove(key)
                return null
            }
            return cached
        }
    }

    private suspend fun streamMetadataValue(original: AniWaveStreamDetail): AniWaveCxDetail? =
        available {
            withTimeoutOrNull(8_000) {
                val matched = available { streamCxMatch(original.card.title, original.year, original.card.kind) }
                    ?: return@withTimeoutOrNull null
                available { cx.withDescription(matched) } ?: matched
            }
        }

    private suspend fun streamCxMatch(title: String, year: Int?, kind: AniWaveKind): AniWaveCxDetail? {
        val formats = when (kind) {
            AniWaveKind.ANIME -> listOf("TV", "TV_SHORT")
            AniWaveKind.MOVIE -> listOf("MOVIE")
            AniWaveKind.OVA -> listOf("OVA", "ONA", "SPECIAL")
        }
        for (format in formats) {
            match.catalogTitle(title, year, format)?.let { return it }
        }
        return null
    }

    private suspend fun recommendationCards(detail: AniWaveCxDetail): List<SearchResponse>? =
        (detail.recommendations.ifEmpty { available { cx.recommendations(detail) }.orEmpty() })
            .map { cxCard(it, false) }
            .ifEmpty { null }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        if (isCasting) return false
        val canonical = aniWaveUrl(data)?.toString() ?: return false
        val failures = mutableListOf<AniWaveFailure>()
        streamWatch(canonical)?.let { watch ->
            val number = watch.number ?: return false
            val native = available { streamCatalog.fullDetail(watch) }
            val episode = native?.episodes?.singleOrNull { it.number == number }
            if (episode != null && episode.servers.isNotEmpty()) {
                val options = streamPlayback.resolve(episode)
                failures += options.failures
                if (emitStreamOptions(options, subtitleCallback, callback)) return true
            }
            val matched = available { streamMatch(watch) }
            if (matched != null) {
                val edition = CxEdition.entries.single { it.key == watch.edition }
                if (loadCxLinks(CxWatch(matched.card.id, number, matched.card.title, edition), subtitleCallback, callback, failures)) return true
            }
            throw ErrorLoadingException(aniWaveFailureMessage(failures, "No supported player is available for this AniWave episode."))
        }
        cxWatch(canonical)?.let { watch ->
            if (loadCxLinks(watch, subtitleCallback, callback, failures)) return true
            if (watch.edition != CxEdition.ALL && failures.any {
                    it.problem == if (watch.edition == CxEdition.DUB) AniWaveProblem.NO_DUB else AniWaveProblem.NO_SUB
                }) {
                val audioName = if (watch.edition == CxEdition.DUB) "English dub" else "Subbed audio"
                throw ErrorLoadingException("$audioName is not listed for episode ${watch.number}. " + aniWaveFailureMessage(failures, ""))
            }
            val streamEpisode = available { streamFallback(watch, canonical) }
            if (streamEpisode != null) {
                val options = streamPlayback.resolve(streamEpisode)
                failures += options.failures
                if (emitStreamOptions(options, subtitleCallback, callback)) return true
            }
            val reason = aniWaveFailureMessage(failures, when (watch.edition) {
                CxEdition.DUB -> "No English dub is available for this episode."
                CxEdition.SUB -> "No subbed player is available for this episode."
                CxEdition.ALL -> "No supported player is available for this episode."
            })
            val context = if (failures.any { it.stage == AniWaveStage.FRAME }) when (watch.edition) {
                CxEdition.DUB -> "AniWave could not load English-dub video for episode ${watch.number}."
                CxEdition.SUB -> "AniWave could not load subbed video for episode ${watch.number}."
                CxEdition.ALL -> "AniWave could not load video for episode ${watch.number}."
            } else null
            throw ErrorLoadingException(listOfNotNull(context, reason).joinToString(" "))
        }
        val url = canonical.toHttpUrlOrNull() ?: return false
        if (!url.isHttps || url.host != "aniwave.si" || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        val fragment = url.fragment
        val secondary = when (fragment?.substringBefore('=')) {
            "aniwave-dub" -> cxWatch(fragment.substringAfter('='))?.takeIf { it.edition == CxEdition.DUB }
            "aniwave-sub" -> cxWatch(fragment.substringAfter('='))?.takeIf { it.edition == CxEdition.SUB }
            else -> null
        }
        if (fragment != null && secondary == null) return false
        val original = url.newBuilder().fragment(null).build().toString()
        suspend fun watchPage() = available {
            Jsoup.parse(get(original), original).takeIf { it.matchesSiEpisode(url.encodedPath, secondary?.number) }
        }
        // Old bookmarks contain the watch URL alone. Parse it once for the mirrors and parent link.
        val page = if (secondary == null) watchPage() else null
        val parent = page?.let(match::parentSeries)
        val publishPrimaryWhenReady = secondary?.edition != CxEdition.DUB && parent?.dubbed != true
        val callbackLock = Any()
        val emitLink: (ExtractorLink) -> Unit = { link -> synchronized(callbackLock) { callback(link) } }
        val emitCaption: (SubtitleFile) -> Unit = { track -> synchronized(callbackLock) { subtitleCallback(track) } }
        return coroutineScope {
            val legacyRequest = async {
                val primaryPage = if (secondary == null) page else watchPage()
                val streams = primaryPage?.let { available { playback.resolve(original, it) } }.orEmpty()
                // Native playback may reject a URL after loadLinks. Publish the original source as soon as it resolves.
                if (publishPrimaryWhenReady) emitLegacy(streams, emitLink)
                primaryPage to streams
            }
            val cxWatch = secondary ?: parent?.let { available { oldMatch(original, it) } }
            val hasCx = cxWatch != null && loadCxLinks(cxWatch, emitCaption, emitLink, failures)
            val (primaryPage, streams) = legacyRequest.await()
            if (!publishPrimaryWhenReady) emitLegacy(streams, emitLink)
            if (streams.isEmpty() && !hasCx) {
                val hosts = primaryPage?.let(playback::unsupportedPlayerHosts).orEmpty()
                    .filterNot { host -> failures.any { it.host == host && it.problem == AniWaveProblem.ENCRYPTED } }
                val frameHosts = primaryPage?.let(playback::knownPlayerHosts).orEmpty()
                throw ErrorLoadingException(if (hosts.isNotEmpty()) {
                    val reason = aniWaveFailureMessage(failures, "No supported backup was found.")
                    "This AniWave episode uses unsupported player hosts: ${hosts.joinToString(", ")}. $reason"
                } else if (frameHosts.isNotEmpty()) {
                    val reason = aniWaveFailureMessage(failures, "No supported backup was found.")
                    "This AniWave episode's frame players (${frameHosts.joinToString(", ")}) did not resolve. $reason"
                } else aniWaveFailureMessage(failures, "No supported guest player is available for this AniWave episode."))
            }
            true
        }
    }

    /**
     * The two catalogs describe the same shows with different numeric IDs. If the
     * primary `.cx` player is unavailable, use an exact title/episode match from
     * the larger `.stream` catalog and let its advertised servers resolve playback.
     */
    private suspend fun streamFallback(watch: CxWatch, sourceUrl: String): AniWaveStreamEpisode? {
        val source = cx.detail(sourceUrl.substringBefore('#')) ?: return null
        if (source.card.id != watch.id) return null
        val sourceTitle = normalizeTitle(source.card.title)
        val sourceYear = source.year ?: source.card.year
        val cards = streamCatalog.search(source.card.title)
        for (card in cards) {
            if (normalizeTitle(card.title) != sourceTitle) continue
            val streamUrl = streamWatch(card.url) ?: continue
            val detail = streamCatalog.fullDetail(streamUrl) ?: continue
            if (!compatibleStreamFormat(detail.card.kind, source.card.format)) continue
            if (sourceYear != null && detail.year != null && sourceYear != detail.year) continue
            val episode = detail.episodes.singleOrNull { it.number == watch.number } ?: continue
            val servers = episode.servers.filter { server ->
                when (watch.edition) {
                    CxEdition.DUB -> server.dubbed == true
                    CxEdition.SUB -> server.dubbed == false
                    CxEdition.ALL -> true
                }
            }
            if (servers.isNotEmpty()) return episode.copy(servers = servers)
        }
        return null
    }

    private fun compatibleStreamFormat(streamKind: AniWaveKind, cxFormat: String): Boolean = when {
        cxFormat.equals("MOVIE", ignoreCase = true) -> streamKind == AniWaveKind.MOVIE
        cxFormat.equals("OVA", ignoreCase = true) ||
            cxFormat.equals("ONA", ignoreCase = true) ||
            cxFormat.equals("SPECIAL", ignoreCase = true) -> streamKind == AniWaveKind.OVA
        cxFormat.equals("TV", ignoreCase = true) ||
            cxFormat.equals("TV_SHORT", ignoreCase = true) -> streamKind == AniWaveKind.ANIME
        else -> false
    }

    private fun normalizeTitle(value: String): String =
        value.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim().replace(Regex("\\s+"), " ")

    private suspend fun emitStreamOptions(
        options: AniWaveCxOptions,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        for (stream in options.streams) {
            callback(newExtractorLink(
                name,
                listOf("AniWaves.stream", stream.server, stream.quality).filter { it.isNotBlank() }.joinToString(" · "),
                stream.url,
                if (stream.hls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO,
            ) {
                headers = stream.headers
                referer = stream.referer
                videoHeight.find(stream.quality)?.groupValues?.get(1)?.toIntOrNull()?.let { quality = it }
            })
        }
        for (caption in options.subtitles) {
            subtitleCallback(newSubtitleFile(caption.language, caption.url) { headers = caption.headers })
        }
        return options.streams.isNotEmpty()
    }

    private suspend fun streamMatch(watch: AniWaveStreamWatch): AniWaveCxDetail {
        val title = catalogDiagnostics { catalogAvailable { streamCatalog.detail(watch) } }
            ?: throw ErrorLoadingException("This AniWave title is unavailable.")
        val kind = when (title.format.uppercase()) {
            "MOVIE" -> AniWaveKind.MOVIE
            "TV", "TV_SHORT" -> AniWaveKind.ANIME
            "OVA", "ONA", "SPECIAL" -> AniWaveKind.OVA
            else -> throw ErrorLoadingException("No supported playback was found for this AniWave title.")
        }
        val matched = catalogDiagnostics { catalogAvailable { streamCxMatch(title.title, title.year, kind) } }
            ?: throw ErrorLoadingException("No supported playback was found for this AniWave title.")
        val episodes = match.catalogEpisodes(title.episodes, matched)
        if (episodes.isEmpty() || (watch.number != null && episodes.none { it.number == watch.number })) {
            throw ErrorLoadingException("No matching episode was found in the supported AniWave catalog.")
        }
        return matched.copy(episodes = episodes)
    }

    private suspend fun emitLegacy(streams: List<AniWaveStream>, callback: (ExtractorLink) -> Unit) {
        for (stream in streams) {
            val displayName = stream.server?.let { "$name · $it" } ?: name
            callback(newExtractorLink(name, displayName, stream.url, ExtractorLinkType.VIDEO) {
                headers = mapOf("User-Agent" to GUEST_USER_AGENT)
                stream.height?.let { quality = it }
            })
        }
    }

    private suspend fun oldMatch(url: String, parent: AniWaveSavedEpisode): CxWatch? {
        val detail = catalog.detail(parent.seriesUrl) ?: return null
        val ep = detail.episodes.singleOrNull {
            it.dubbed == parent.dubbed && it.number == parent.number && it.url.trimEnd('/') == url.trimEnd('/')
        } ?: return null
        val matched = match.series(detail) ?: return null
        val sameEpisode = match.episode(detail, ep, matched) ?: return null
        return CxWatch(matched.card.id, sameEpisode.number, matched.card.title, CxEdition.single(parent.dubbed))
    }

    private suspend fun loadCxLinks(
        watch: CxWatch, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit,
        failures: MutableList<AniWaveFailure>,
    ): Boolean {
        val options = coroutineScope {
            val requests = watch.edition.audioChoices.map { dub ->
                async {
                    dub to try {
                        aniWaveFetch(AniWaveStage.PLAYER, CX_ORIGIN) { resolveCx(watch.id, watch.number, dub, watch.title, null) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: AniWaveRequestException) {
                        AniWaveCxOptions(failures = listOf(error.failure))
                    } catch (_: Exception) {
                        AniWaveCxOptions(failures = listOf(AniWaveFailure.at(AniWaveStage.PLAYER, CX_ORIGIN, AniWaveProblem.INVALID)))
                    }
                }
            }
            requests.map { it.await() }
        }
        val streams = mutableSetOf<String>()
        val captions = linkedMapOf<String, Pair<AniWaveCxSubtitle, String>>()
        for ((dub, option) in options) {
            failures += option.failures
            if (option.streams.isEmpty()) continue
            val edition = if (dub) "English dub" else "Subbed"
            for (stream in option.streams) {
                if (!streams.add(stream.url)) continue
                val label = listOf("AniWave.cx", edition, stream.server, stream.quality).filter { it.isNotBlank() }.joinToString(" · ")
                callback(newExtractorLink(
                    name, label, stream.url, if (stream.hls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO,
                ) {
                    headers = stream.headers
                    referer = stream.referer
                    // Auto is an adaptive master. Report a resolution only when the source specifies one.
                    videoHeight.find(stream.quality)?.groupValues?.get(1)?.toIntOrNull()?.let { quality = it }
                })
            }
            for (caption in option.subtitles) {
                captions.getOrPut(caption.url) { caption to edition }
            }
        }
        val ambiguous = captions.values.groupBy { it.first.language }
            .filterValues { rows -> rows.map { it.second }.distinct().size > 1 }.keys
        for ((url, track) in captions) {
            val (caption, edition) = track
            val label = if (caption.language in ambiguous) "${caption.language} ($edition)" else caption.language
            subtitleCallback(newSubtitleFile(label, url) { headers = caption.headers })
        }
        return streams.isNotEmpty()
    }
}

private val guestHttp by lazy {
    OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).followRedirects(false).build()
}

private val aniListRequests = AniListRequestPolicy()

private suspend fun aniWaveGuestJson(url: String, body: String): String = aniListRequests.request(url) { endpoint ->
    guestText(Request.Builder().url(endpoint).post(body.toRequestBody("application/json".toMediaType())))
}

internal suspend fun aniWaveGuestPage(url: String): String = guestText(Request.Builder().url(url))

private suspend fun guestText(builder: Request.Builder): String {
    val request = builder.header("User-Agent", GUEST_USER_AGENT).build()
    return withAniWaveMirror(request.url.toString()) { url ->
        aniWaveFetch(AniWaveStage.CATALOG, url) {
            guestHttp.newCall(request.newBuilder().url(url).build()).readGuestBody { response ->
                response.requireAniWaveSuccess(AniWaveStage.CATALOG)
                response.body.string()
            }
        }
    }
}

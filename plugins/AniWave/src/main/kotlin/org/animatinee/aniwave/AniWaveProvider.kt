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
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

// Keep the same client identity from the guest player request through MP4 startup and seeking.
private const val GUEST_USER_AGENT = "AniMatinee-AniWave/1.0 (CloudStream)"
private const val CX_ORIGIN = "https://aniwave.cx"
private val cxWatchPath = Regex("""/watch/(?:([a-z0-9]+(?:-[a-z0-9]+)*)-)?([1-9][0-9]*)/ep-([1-9][0-9]*)""")
private val videoHeight = Regex("""(?i)\b(\d{3,4})p\b""")

private data class CxWatch(val id: Int, val number: Int, val title: String, val dubOnly: Boolean)

private fun cxWatch(value: String): CxWatch? {
    val url = value.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.host != "aniwave.cx" || url.port != 443 || url.username.isNotEmpty() ||
        url.password.isNotEmpty() || url.query != null) return null
    val path = cxWatchPath.matchEntire(url.encodedPath) ?: return null
    val id = path.groupValues[2].toIntOrNull() ?: return null
    val number = path.groupValues[3].toIntOrNull() ?: return null
    val edition = url.fragment?.substringBefore('|')
    if (edition != null && edition != "dub" && edition != "all") return null
    val title = url.fragment?.substringAfter('|', "").orEmpty().ifBlank { path.groupValues[1].replace('-', ' ') }
    return CxWatch(id, number, title, edition == "dub")
}

private fun cxEpisodeUrl(card: AniWaveCxCard, number: Int, dubOnly: Boolean): String {
    // The fragment is local bookmark data. The dated media URL is resolved at play time.
    val watch = card.url.substringBeforeLast("/ep-") + "/ep-$number"
    val edition = if (dubOnly) "dub" else "all"
    return checkNotNull(watch.toHttpUrlOrNull()).newBuilder().fragment("$edition|${card.title}").build().toString()
}

private suspend fun <T> available(block: suspend () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

internal class AniWaveProvider(
    private val get: suspend (String) -> String,
    postJson: suspend (String, String) -> String,
    private val resolveCx: suspend (Int, Int, Boolean, String, Int?) -> AniWaveCxOptions = AniWaveCxPlayback()::resolve,
) : MainAPI() {
    constructor(get: suspend (String) -> String = ::aniWaveGuestPage) : this(get, ::aniWaveGuestJson)
    override var name = "AniWave"
    override var mainUrl = "https://aniwave.si"
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)
    override val hasMainPage = true
    override val mainPage = buildList {
        for (shelf in AniWaveShelf.entries) {
            if (shelf == AniWaveShelf.DUBBED) continue
            add(MainPageData(name = shelf.label, data = shelf.data))
            if (shelf == AniWaveShelf.LATEST) add(MainPageData(name = AniWaveCxShelf.DUBBED.label, data = AniWaveShelf.DUBBED.data))
        }
    }
    override val hasDownloadSupport = false
    override val hasChromecastSupport = false

    private val catalog = AniWaveCatalog(mainUrl, get)
    private val playback = AniWavePlayback(get)
    private val cx = AniWaveCxCatalog(CX_ORIGIN, get, postJson)
    private val match = AniWaveDubMatch(cx::search, cx::detail)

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

    private fun cxType(format: String) = when (format) {
        "MOVIE" -> TvType.AnimeMovie
        "OVA" -> TvType.OVA
        else -> TvType.Anime
    }

    private fun cxCard(item: AniWaveCxCard, dubOnly: Boolean, disambiguate: Boolean = false): SearchResponse {
        val title = if (disambiguate) "${item.title} (AniWave.cx)" else item.title
        val url = if (dubOnly) item.url + "#dub" else item.url
        return newAnimeSearchResponse(title, url, cxType(item.format), fix = false) {
            posterUrl = item.poster
            if (dubOnly) addDubStatus(true)
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (request.data == AniWaveShelf.DUBBED.data) {
            val result = available { cx.home(page, AniWaveCxShelf.DUBBED) }
                ?: return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
            if (result.cards.isEmpty()) return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
            return newHomePageResponse(request, result.cards.map { cxCard(it, dubOnly = true) }, hasNext = result.hasNext)
        }
        val shelf = AniWaveShelf.entries.firstOrNull { it.data == request.data }
            ?: throw ErrorLoadingException("This AniWave category is unavailable.")
        val result = available { catalog.home(page, shelf) }
            ?: return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
        if (page == 1 && result.cards.isEmpty()) {
            return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
        }
        return newHomePageResponse(request, result.cards.map(::card), hasNext = result.hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val term = query.trim().takeIf { it.isNotEmpty() } ?: return emptyList()
        return coroutineScope {
            val legacyRequest = async { available { catalog.search(term) } }
            val cxRequest = async { available { cx.search(term) } }
            val legacy = legacyRequest.await()
            val newer = cxRequest.await()
            if (legacy == null && newer == null) throw ErrorLoadingException("Unable to search either AniWave catalog.")
            val original = legacy.orEmpty()
            val additional = newer.orEmpty()
            val legacyNames = original.map { it.title.trim().lowercase() }.toSet()
            buildList<SearchResponse> {
                for (i in 0 until maxOf(original.size, additional.size)) {
                    original.getOrNull(i)?.let { add(card(it)) }
                    additional.getOrNull(i)?.let { add(cxCard(it, false, it.title.trim().lowercase() in legacyNames)) }
                }
            }.distinctBy { it.url }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        cxWatch(url)?.let { watch ->
            val detail = cx.detail(url.substringBefore('#')) ?: throw ErrorLoadingException("This AniWave.cx title is unavailable.")
            return cxDetail(detail, url, watch.dubOnly)
        }
        val detail = catalog.detail(url) ?: throw ErrorLoadingException("This AniWave title is unavailable.")
        val item = detail.card
        val type = item.kind.tvType
        val matched = match.series(detail)
        if (detail.episodes.isEmpty() && matched != null && matched.episodes.isNotEmpty()) {
            return cxDetail(matched, url, dubOnly = true).also {
                it.plot = listOfNotNull("AniWave.cx lists these episodes for the matching edition. English dub availability is checked when you play.", detail.plot ?: matched.plot).joinToString("\n\n")
            }
        }
        fun bookmark(ep: AniWaveEpisode): String {
            val sameEpisode = matched?.let { match.episode(detail, ep, it) } ?: return ep.url
            val secondary = cxEpisodeUrl(matched.card, sameEpisode.number, dubOnly = true)
            return ep.url.toHttpUrlOrNull()?.newBuilder()?.fragment("aniwave-dub=$secondary")?.build()?.toString() ?: ep.url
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
                    addEpisodes(status, episodes.map { ep ->
                        newEpisode(bookmark(ep), initializer = {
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

    private suspend fun cxDetail(detail: AniWaveCxDetail, url: String, dubOnly: Boolean): LoadResponse {
        val item = detail.card
        val type = cxType(item.format)
        val response = if (type == TvType.AnimeMovie && detail.episodes.size <= 1) {
            val ep = detail.episodes.singleOrNull()
            newMovieLoadResponse(item.title, url, type, dataUrl = ep?.let { cxEpisodeUrl(item, it.number, dubOnly) }.orEmpty())
        } else {
            newAnimeLoadResponse(item.title, url, type) {
                // The metadata lists episode numbers. Only a playback response confirms the audio for an episode.
                addEpisodes(DubStatus.None, detail.episodes.map { ep ->
                    newEpisode(cxEpisodeUrl(item, ep.number, dubOnly), initializer = {
                        episode = ep.number
                        name = ep.title
                        posterUrl = ep.poster ?: item.poster
                        description = ep.plot
                    }, fix = false)
                })
            }
        }
        response.posterUrl = item.poster
        response.backgroundPosterUrl = detail.banner
        response.plot = when {
            detail.episodes.isEmpty() -> listOfNotNull("AniWave.cx lists no episodes for this title.", detail.plot).joinToString("\n\n")
            dubOnly -> listOfNotNull("English dub availability is checked when you play an episode.", detail.plot).joinToString("\n\n")
            else -> detail.plot
        }
        response.year = detail.year
        response.tags = detail.genres
        response.duration = detail.duration
        return response
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        if (isCasting) return false
        cxWatch(data)?.let { watch ->
            if (loadCxLinks(watch, subtitleCallback, callback)) return true
            throw ErrorLoadingException(if (watch.dubOnly) "No English dub is available for this episode." else "No supported player is available for this episode.")
        }
        val url = data.toHttpUrlOrNull() ?: return false
        if (!url.isHttps || url.host != "aniwave.si" || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        val fragment = url.fragment
        val secondary = if (fragment?.startsWith("aniwave-dub=") == true) cxWatch(fragment.removePrefix("aniwave-dub="))?.takeIf { it.dubOnly } else null
        if (fragment != null && secondary == null) return false
        val original = url.newBuilder().fragment(null).build().toString()
        // Bare watch URLs persisted by earlier releases can still recover their publisher-linked series.
        val oldDub = secondary == null && url.encodedPath.contains("dub", ignoreCase = true)
        val page = if (oldDub) available { get(original) } else null
        return coroutineScope {
            val legacyRequest = async {
                if (oldDub && page == null) emptyList() else available { playback.resolve(original, page) }.orEmpty()
            }
            val cxWatch = secondary ?: if (page != null) available { oldDubMatch(original, page) } else null
            val hasCx = cxWatch != null && loadCxLinks(cxWatch, subtitleCallback, callback)
            val streams = legacyRequest.await()
            for (stream in streams) {
                val displayName = stream.server?.let { "$name · $it" } ?: name
                callback(newExtractorLink(name, displayName, stream.url, ExtractorLinkType.VIDEO) {
                    headers = mapOf("User-Agent" to GUEST_USER_AGENT)
                    stream.height?.let { quality = it }
                })
            }
            if (streams.isEmpty() && !hasCx) throw ErrorLoadingException("No supported guest player is available for this AniWave episode.")
            true
        }
    }

    private suspend fun oldDubMatch(url: String, page: String): CxWatch? {
        val parent = match.parentSeries(url, page) ?: return null
        val detail = catalog.detail(parent.seriesUrl) ?: return null
        val ep = detail.episodes.singleOrNull {
            it.dubbed == true && it.number == parent.number && it.url.trimEnd('/') == url.trimEnd('/')
        } ?: return null
        val matched = match.series(detail) ?: return null
        val sameEpisode = match.episode(detail, ep, matched) ?: return null
        return CxWatch(matched.card.id, sameEpisode.number, matched.card.title, dubOnly = true)
    }

    private suspend fun loadCxLinks(watch: CxWatch, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val options = coroutineScope {
            val editions = if (watch.dubOnly) listOf(true) else listOf(true, false)
            val requests = editions.map { dub -> async { dub to available { resolveCx(watch.id, watch.number, dub, watch.title, null) } } }
            requests.map { it.await() }
        }
        val streams = mutableSetOf<String>()
        val captions = linkedMapOf<String, Pair<String, String>>()
        for ((dub, option) in options) {
            if (option == null || option.streams.isEmpty()) continue
            val edition = if (dub) "English dub" else "Subbed"
            for (stream in option.streams) {
                if (!streams.add(stream.url)) continue
                val label = listOf("AniWave.cx", edition, stream.server, stream.quality).filter { it.isNotBlank() }.joinToString(" · ")
                callback(newExtractorLink(name, label, stream.url, ExtractorLinkType.M3U8) {
                    // Auto is an adaptive master. Report a resolution only when the source specifies one.
                    videoHeight.find(stream.quality)?.groupValues?.get(1)?.toIntOrNull()?.let { quality = it }
                })
            }
            for (caption in option.subtitles) {
                captions.getOrPut(caption.url) { caption.language to edition }
            }
        }
        val ambiguous = captions.values.groupBy { it.first }.filterValues { rows -> rows.distinct().size > 1 }.keys
        for ((url, track) in captions) {
            val (language, edition) = track
            val label = if (language in ambiguous) "$language ($edition)" else language
            subtitleCallback(newSubtitleFile(label, url))
        }
        return streams.isNotEmpty()
    }
}

private val guestHttp by lazy {
    OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).followRedirects(false).build()
}

private suspend fun aniWaveGuestJson(url: String, body: String): String = guestText(
    Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType())),
)

internal suspend fun aniWaveGuestPage(url: String): String = guestText(Request.Builder().url(url))

private suspend fun guestText(builder: Request.Builder): String = withContext(Dispatchers.IO) {
    try {
        val request = builder.header("User-Agent", GUEST_USER_AGENT).build()
        guestHttp.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw ErrorLoadingException("AniWave returned HTTP ${response.code}.")
            response.body.string()
        }
    } catch (_: IOException) {
        throw ErrorLoadingException("Unable to reach the AniWave catalog or player.")
    }
}

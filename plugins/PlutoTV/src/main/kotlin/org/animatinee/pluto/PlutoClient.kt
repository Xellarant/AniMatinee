/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Guest bootstrap, VOD requests and data mapping adapted from Bnyro/GermanProviders,
 * PlutoTV/src/main/kotlin/com/bnyro/PlutoTV.kt at 2589f45f9cace1e01ac53d82a825a1a8d400b070.
 * https://github.com/Bnyro/GermanProviders
 */
package org.animatinee.pluto

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal data class PlutoCategory(val name: String, val items: List<PlutoTitle>)
internal const val ENGLISH_ANIME_CATEGORY = "Anime Favorites in English"

internal data class PlutoTitle(
    val id: String, val type: String, val name: String, val genre: String?,
    val description: String?, val durationMinutes: Int?,
    val posterUrl: String?, val backgroundPosterUrl: String?,
)

internal data class PlutoEpisode(
    val id: String, val name: String, val season: Int?, val number: Int?,
    val description: String?, val durationMinutes: Int?,
    val posterUrl: String?,
)

// Credentials and session-scoped URLs must never become saved episode data or appear in logs.
internal class PlutoPlayback(val url: HttpUrl, val authorization: String)

internal class PlutoClient(
    http: OkHttpClient = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build(),
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val http = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val json = ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
    private val clientId = UUID.randomUUID().toString()
    private val guestLock = Mutex()
    private var cachedGuest: Guest? = null

    suspend fun categories(): List<PlutoCategory> = withGuest { guest ->
        categoryPage(guest, includeItems = true).categories
            ?.mapNotNull { it?.toShelf() } ?: throw IOException("Pluto TV returned no category list.")
    }

    private suspend fun categoryPage(guest: Guest, includeItems: Boolean, page: Int? = null, offset: Int? = null): Categories {
        val url = guest.vod.newBuilder().addPathSegments("v4/vod/categories")
            .addQueryParameter("includeItems", includeItems.toString())
        page?.let { url.addQueryParameter("page", it.toString()) }
        offset?.let { url.addQueryParameter("offset", it.toString()) }
        return fetch(url.build(), guest.bearer, Categories::class.java)
    }

    suspend fun englishAnimeShelf(): PlutoCategory? = withGuest { guest ->
        // Pluto's offset is the page size. Find the shelf in the lightweight
        // names-only directory, then load only that shelf's VOD cards.
        for (page in 1..MAX_DIRECTORY_PAGES) {
            val directory = categoryPage(guest, false, page, DIRECTORY_PAGE_SIZE)
            val rows = directory.categories ?: break
            if (directory.page != page || directory.offset != DIRECTORY_PAGE_SIZE) break
            val index = rows.indexOfFirst { it?.name.equals(ENGLISH_ANIME_CATEGORY, ignoreCase = true) }
            if (index >= 0) {
                val id = validId(rows[index]?.id) ?: break
                val position = (page - 1) * DIRECTORY_PAGE_SIZE + index + 1
                val result = categoryPage(guest, true, position, 1)
                // A rotation between requests must not present a different genre as English audio.
                val match = result.categories?.singleOrNull()
                return@withGuest match?.takeIf {
                    result.page == position && result.offset == 1 && it.id == id &&
                        it.name.equals(ENGLISH_ANIME_CATEGORY, ignoreCase = true)
                }?.toShelf()
            }
            if (page >= (directory.totalPages ?: 1) || rows.size != DIRECTORY_PAGE_SIZE) break
        }
        null
    }

    suspend fun search(query: String): List<PlutoTitle> {
        if (query.isBlank()) return emptyList()
        return withGuest { guest ->
            val url = guest.search.newBuilder().addPathSegments("v1/search")
                .addQueryParameter("q", query).addQueryParameter("limit", "100").build()
            val hits = fetch(url, guest.bearer, Search::class.java).data
                ?: throw IOException("Pluto TV returned no search result list.")
            val ids = hits.filterNotNull().filter { it.type != "channel" && it.type != "timeline" }
                .mapNotNull { validId(it.id) }.distinct().take(100)
            // Small VOD batches match the verified search/detail flow. Return hits
            // in search order even if /items reorders them or omits expired titles.
            ids.chunked(12).flatMap { batch ->
                val details = items(guest, batch).mapNotNull { it.title() }.associateBy { it.id }
                batch.mapNotNull(details::get)
            }
        }
    }

    suspend fun title(id: String): PlutoTitle? {
        if (validId(id) == null) return null
        return withGuest { guest -> items(guest, listOf(id)).firstOrNull { it.id == id }?.title() }
    }

    suspend fun episodes(seriesId: String): List<PlutoEpisode> {
        if (validId(seriesId) == null) return emptyList()
        return withGuest { guest ->
            seasons(guest, seriesId).flatMap { season ->
                season.episodes.orEmpty().mapNotNull { row -> row?.episode(season.number) }
            }.distinctBy { it.id }
        }
    }

    suspend fun playback(titleId: String, episodeId: String? = null): PlutoPlayback? {
        if (validId(titleId) == null || (episodeId != null && validId(episodeId) == null)) return null
        return withGuest { guest ->
            // Obtain the stitched path and bearer in the same session at playback time.
            val stitched = if (episodeId == null) {
                items(guest, listOf(titleId)).firstOrNull { it.type == "movie" && it.id == titleId }?.stitched
            } else {
                seasons(guest, titleId).asSequence().flatMap { it.episodes.orEmpty().asSequence().filterNotNull() }
                    .firstOrNull { it.id == episodeId }?.stitched
            }
            stitched?.url(guest.stitcher)?.let { PlutoPlayback(it, guest.bearer) }
        }
    }

    private suspend fun items(guest: Guest, ids: List<String>): List<Item> {
        val url = guest.vod.newBuilder().addPathSegments("v4/vod/items")
            .addQueryParameter("ids", ids.joinToString(",")).build()
        return fetch(url, guest.bearer, Array<Item>::class.java).filterNotNull()
    }

    private suspend fun seasons(guest: Guest, seriesId: String): List<Season> {
        val url = guest.vod.newBuilder().addPathSegments("v4/vod/series")
            .addPathSegment(seriesId).addPathSegment("seasons").build()
        val seasons = fetch(url, guest.bearer, SeasonResponse::class.java).seasons?.filterNotNull()
            ?: throw IOException("Pluto TV returned no season list.")
        if (seasons.any { it.episodes == null }) throw IOException("Pluto TV returned an incomplete season.")
        return seasons
    }

    private class Guest(
        val vod: HttpUrl, val search: HttpUrl, val stitcher: HttpUrl, val bearer: String,
        val issuedAt: Long, val lifetimeMillis: Long,
    )

    private suspend fun guest(rejected: Guest? = null): Guest = guestLock.withLock {
        val previous = cachedGuest
        if (previous != null && previous !== rejected && nowMillis() - previous.issuedAt < previous.lifetimeMillis) {
            return@withLock previous
        }
        val url = "https://boot.pluto.tv/v4/start".toHttpUrl().newBuilder()
            .addQueryParameter("appName", "web").addQueryParameter("appVersion", "9.22.0")
            .addQueryParameter("deviceVersion", "142.0.0").addQueryParameter("deviceModel", "web")
            .addQueryParameter("deviceMake", "firefox").addQueryParameter("clientID", clientId)
            .addQueryParameter("clientModelNumber", "1.0.0").build()
        val issuedAt = nowMillis()
        val boot = fetch(url, null, Boot::class.java)
        if (boot.isSuspicious != false) throw IOException("Pluto TV did not accept the guest session.")
        val token = boot.sessionToken?.takeIf { TOKEN.matches(it) }
            ?: throw IOException("Pluto TV did not return a usable guest credential.")
        val ttl = boot.refreshInSec?.takeIf { it > 0 }?.let(TimeUnit.SECONDS::toMillis)
            ?: throw IOException("Pluto TV did not return a guest session lifetime.")
        val servers = boot.servers ?: throw IOException("Pluto TV did not return its service addresses.")
        Guest(
            server(servers.vod), server(servers.search), server(servers.stitcher), "Bearer $token",
            issuedAt, ttl - minOf(30_000L, ttl / 10),
        ).also { cachedGuest = it }
    }

    private suspend fun <T> withGuest(block: suspend (Guest) -> T): T {
        val current = guest()
        return try {
            block(current)
        } catch (failure: HttpFailure) {
            if (failure.status != 401) throw failure
            // A concurrent request may already have replaced this same rejected session.
            block(guest(rejected = current))
        }
    }

    private class HttpFailure(val status: Int) : IOException("Pluto TV returned HTTP $status.")

    private suspend fun <T : Any> fetch(url: HttpUrl, bearer: String?, type: Class<T>): T =
        suspendCancellableCoroutine { waiting ->
            val request = Request.Builder().url(url)
            if (bearer != null) request.header("Authorization", bearer)
            val call = http.newCall(request.build())
            waiting.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    waiting.resumeWith(Result.failure(IOException("Could not reach Pluto TV.")))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use {
                            if (!it.isSuccessful) throw HttpFailure(it.code)
                            val source = it.body.source()
                            if (source.request(MAX_JSON_BYTES + 1)) throw IOException("Oversized response")
                            val value = json.readValue(source.inputStream(), type)
                                ?: throw IOException("Empty JSON value")
                            Result.success(value)
                        }
                    } catch (failure: HttpFailure) {
                        Result.failure(failure)
                    } catch (_: Exception) {
                        // Raw body, signed paths, and server exception details must not be logged.
                        Result.failure(IOException("Pluto TV returned an unreadable or oversized response."))
                    }
                    waiting.resumeWith(result)
                }
            })
        }

    private class Boot {
        @set:JsonProperty("isSuspicious") var isSuspicious: Boolean? = null
        var refreshInSec: Long? = null
        var sessionToken: String? = null
        var servers: Servers? = null
    }

    private class Servers {
        var vod: String? = null
        var search: String? = null
        var stitcher: String? = null
    }

    private class Categories {
        var categories: List<Category?>? = null
        var page: Int? = null
        var offset: Int? = null
        var totalPages: Int? = null
    }
    private class Category {
        @set:JsonProperty("_id") var id: String? = null
        var name: String? = null
        var items: List<Item?>? = null

        fun toShelf(): PlutoCategory? {
            val shelfName = name?.takeIf(String::isNotBlank) ?: return null
            val entries = items ?: throw IOException("Pluto TV returned an incomplete category.")
            return PlutoCategory(shelfName, entries.mapNotNull { it?.title() })
        }
    }

    private class Search { var data: List<Hit?>? = null }
    private class Hit {
        var id: String? = null
        var type: String? = null
    }

    private class SeasonResponse { var seasons: List<Season?>? = null }
    private class Season {
        var number: Int? = null
        var episodes: List<Item?>? = null
    }

    private class Item {
        @set:JsonProperty("_id") var id: String? = null
        var type: String? = null
        var name: String? = null
        var genre: String? = null
        var description: String? = null
        var originalContentDuration: Long? = null
        var season: Int? = null
        var number: Int? = null
        var stitched: Stitched? = null
        // Optional image fields vary between titles. An unexpected shape should
        // drop only that image, including when a single entry in covers is malformed.
        var covers: JsonNode? = null
        var featuredImage: JsonNode? = null
        var poster16_9: JsonNode? = null

        private fun minutes() = originalContentDuration?.takeIf { it > 0 }
            ?.let { TimeUnit.MILLISECONDS.toMinutes(it) }?.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()

        private fun coverUrl(aspectRatio: String? = null): String? {
            val entries = covers?.takeIf { it.isArray } ?: return null
            for (entry in entries) {
                if (aspectRatio != null && entry.path("aspectRatio").textValue() != aspectRatio) continue
                imageUrl(entry.path("url"))?.let { return it }
            }
            return null
        }

        fun title(): PlutoTitle? {
            val key = validId(id) ?: return null
            val kind = type?.takeIf { it == "movie" || it == "series" } ?: return null
            val title = name?.takeIf(String::isNotBlank) ?: return null
            val featured = imageUrl(featuredImage?.path("path"))
            val wide = imageUrl(poster16_9?.path("path"))
            val poster = coverUrl("347:500") ?: coverUrl("1:1") ?: coverUrl() ?: featured ?: wide
            val background = featured ?: wide ?: coverUrl("16:9") ?: coverUrl("4:3")
            return PlutoTitle(key, kind, title, genre, description, minutes(), poster, background)
        }

        fun episode(seasonNumber: Int?): PlutoEpisode? {
            val key = validId(id) ?: return null
            val title = name?.takeIf(String::isNotBlank) ?: return null
            val poster = imageUrl(poster16_9?.path("path")) ?: coverUrl("16:9") ?: coverUrl("4:3")
                ?: coverUrl()
            return PlutoEpisode(key, title, season ?: seasonNumber, number, description, minutes(), poster)
        }
    }

    private class Stitched {
        var path: String? = null
        var type: String? = null

        fun url(server: HttpUrl): HttpUrl? {
            if (type != null && type != "hls") return null
            val path = path ?: return null
            if (!path.startsWith('/') || path.startsWith("//")) return null
            if (path.any { it.isWhitespace() || it == '\\' || it == '#' }) return null
            val base = server.newBuilder().addPathSegment("v2").build()
            val result = (base.toString() + path).toHttpUrlOrNull() ?: return null
            return result.takeIf { it.host == base.host && it.encodedPath.startsWith(base.encodedPath + "/") }
        }
    }

    private companion object {
        const val DIRECTORY_PAGE_SIZE = 1000
        const val MAX_DIRECTORY_PAGES = 4
        const val MAX_JSON_BYTES = 25L * 1024 * 1024
        val ID = Regex("[A-Za-z0-9_-]{1,128}")
        val TOKEN = Regex("[A-Za-z0-9._~+/=-]{1,16384}")
        fun validId(value: String?) = value?.takeIf(ID::matches)

        fun imageUrl(node: JsonNode?): String? {
            val value = node?.textValue() ?: return null
            val uri = try { URI(value) } catch (_: URISyntaxException) { return null }
            // Pluto serves the same generic JPEG here even when the episode has its own cover.
            if (uri.rawPath?.startsWith("/assets/images/default/") == true) return null
            return value.takeIf {
                uri.scheme.equals("https", ignoreCase = true) && uri.host.equals("images.pluto.tv", ignoreCase = true) &&
                    (uri.port == -1 || uri.port == 443) && uri.rawUserInfo == null && uri.rawFragment == null
            }
        }

        fun server(value: String?): HttpUrl = value?.toHttpUrlOrNull()?.takeIf {
            it.isHttps && it.port == 443 && (it.host == "pluto.tv" || it.host.endsWith(".pluto.tv")) &&
                it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
        } ?: throw IOException("Pluto TV returned an invalid service address.")
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.cineverse

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.lang.System.nanoTime
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

internal class CineverseClient(
    private val brand: CineverseBrand,
    private val fetch: suspend (String) -> String = ::guestGet,
) : CineverseCatalog {
    private val host = URI(brand.baseUrl).host
    private val mapper = ObjectMapper()
    private val detailsCache = LinkedHashMap<String, Timed<CineverseDetails?>>(64, 0.75f, true)
    @Volatile private var catalogCache: Timed<List<TitleRef>>? = null

    override suspend fun shelfPage(page: Int): CineversePage {
        if (page < 1) return CineversePage(emptyList(), false)
        val refs = catalog()
        val start = (page.toLong() - 1) * PAGE_SIZE
        if (start >= refs.size) return CineversePage(emptyList(), false)
        val end = minOf(start + PAGE_SIZE, refs.size.toLong()).toInt()
        return CineversePage(previews(refs.subList(start.toInt(), end)), end < refs.size)
    }

    override suspend fun search(query: String): List<CineverseTitle> {
        val term = searchKey(query)
        if (term.isBlank()) return emptyList()
        val matches = catalog().filter { it.key.contains(term) }
            .sortedBy { if (it.key == term) 0 else if (it.key.startsWith(term)) 1 else 2 }
        return previews(matches.take(2 * PAGE_SIZE))
    }

    private suspend fun catalog(): List<TitleRef> {
        catalogCache?.takeIf { it.fresh() }?.let { return it.value }
        // Both sites advertise this public title sitemap in their robots-linked sitemap index.
        val xml = fetch("${brand.baseUrl}/sitemap-movies-shows.xml")
        val records = Jsoup.parse(xml, "", Parser.xmlParser()).select("urlset > url > loc")
            .mapNotNull { reference(it.text(), "watch") }.distinctBy { it.url }
        if (records.isEmpty()) throw IOException("${brand.displayName} returned no title links.")
        // Sitemaps cluster premium titles. Sample across the full list on each page while
        // visiting every published ID exactly once, including when the last page is short.
        val lanes = minOf(PAGE_SIZE, records.size)
        fun boundary(lane: Int) = ((lane.toLong() * records.size + lanes - 1) / lanes).toInt()
        val ordered = buildList {
            for (offset in 0 until boundary(1)) {
                for (lane in 0 until lanes) {
                    val i = boundary(lane) + offset
                    if (i < boundary(lane + 1)) add(records[i])
                }
            }
        }.distinctBy { it.id }
        catalogCache = Timed(ordered)
        return ordered
    }

    private suspend fun previews(refs: List<TitleRef>): List<CineverseTitle> {
        // Limit simultaneous full HTML responses on a TV and keep source order.
        return refs.chunked(3).flatMap { group ->
            coroutineScope { group.map { async { lookup(it.url)?.title } }.awaitAll() }.filterNotNull()
        }
    }

    override suspend fun lookup(detailUrl: String): CineverseDetails? {
        val ref = reference(detailUrl, "details") ?: return null
        synchronized(detailsCache) { detailsCache[ref.url] }?.takeIf { it.fresh() }?.let { return it.value }
        val html = try { fetch(ref.url) } catch (_: RetiredTitle) { "" }
        val result = if (html.isEmpty()) null else {
            val data = Jsoup.parse(html).selectFirst("script#__NEXT_DATA__")?.data()
                ?: throw IOException("${brand.displayName} returned an unreadable title page.")
            val item = mapper.readTree(data).at("/props/pageProps/itemDetailsData")
            parseDetails(ref, item)
        }
        synchronized(detailsCache) {
            detailsCache[ref.url] = Timed(result)
            if (detailsCache.size > 96) detailsCache.remove(detailsCache.keys.first())
        }
        return result
    }

    private fun parseDetails(ref: TitleRef, item: JsonNode): CineverseDetails? {
        if (item.text("item_id") != ref.id || item.path("is_playback_available").asBoolean(true) == false) return null
        val title = item.text("title") ?: return null
        val series = when (item.text("type")) {
            "vod" -> false
            "episodic" -> true
            else -> return null
        }
        // Anonymous SSR supplies one current episode, even when a series has many seasons.
        // A premium series can have a free premiere; a premium-only title is ineligible.
        val episode = if (series) parseEpisode(item.path("paused_episode")) else null
        if (item.text("subscriber_type") != "free" && episode == null) return null
        val details = item.path("details")
        val poster = image(item.text("thumb_port_hd")) ?: image(item.text("thumb_port")) ?: image(details.text("thumb_high"))
        val backdrop = image(item.text("full_bg_hd")) ?: image(details.text("full_bg_hd")) ?: image(item.text("web_land_back"))
        val genres = item.text("genres")?.split(',')?.map { it.trim() }?.filter { it.isNotBlank() }?.distinct().orEmpty()
        val anime = genres.any { it.equals("Anime", true) || (brand == CineverseBrand.RETROCRUSH && it.equals("Animated", true)) }
        return CineverseDetails(
            CineverseTitle(ref.url, title, series, poster, backdrop, anime),
            description = item.text("description") ?: item.text("small_description"),
            year = item.text("pub_year")?.toIntOrNull()?.takeIf { it in 1000..9999 },
            durationMinutes = minutes(item),
            genres = genres, contentRating = item.text("rating_code") ?: item.text("age_rating"),
            episodes = listOfNotNull(episode),
        )
    }

    private fun parseEpisode(node: JsonNode): CineverseEpisode? {
        if (node.text("type") != "episode" || node.text("subscriber_type") != "free") return null
        val id = node.text("item_id")?.takeIf { ID.matches(it) } ?: return null
        return CineverseEpisode(
            id, node.text("title") ?: return null,
            season = node.path("season").asInt(-1).takeIf { it >= 0 },
            number = node.path("episode").asInt(-1).takeIf { it >= 0 },
            description = node.text("description") ?: node.text("small_description"),
            posterUrl = image(node.text("thumbnail")), durationMinutes = minutes(node),
        )
    }

    private fun reference(value: String, route: String): TitleRef? {
        val uri = secureUri(value) ?: return null
        if (uri.host !in setOf(host, host.removePrefix("www.")) || uri.rawQuery != null) return null
        val parts = uri.rawPath.orEmpty().split('/')
        val decoded = uri.path.orEmpty().split('/')
        if (parts.size != 4 || decoded.size != 4 || parts[1] != route || !ID.matches(parts[2])) return null
        val slug = decoded[3]
        if (slug.isBlank() || slug in setOf(".", "..") || '\\' in slug || slug.any { it.isISOControl() }) return null
        return TitleRef(parts[2], "${brand.baseUrl}/details/${parts[2]}/${parts[3]}", searchKey(slug))
    }

    private fun image(value: String?): String? {
        val uri = secureUri(value ?: return null) ?: return null
        return uri.toASCIIString().takeIf { uri.host == "cdn.matchpoint.tv" || uri.host == host }
    }

    private fun secureUri(value: String): URI? {
        val uri = try { URI(value) } catch (_: URISyntaxException) { return null }
        return uri.takeIf { it.scheme.equals("https", true) && it.host != null && it.port in setOf(-1, 443) &&
            it.rawUserInfo == null && it.rawFragment == null }
    }

    private fun minutes(node: JsonNode): Int? =
        (node.path("duration").asLong(0) / 60_000).takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()

    private fun JsonNode.text(field: String): String? =
        path(field).takeIf { it.isTextual || it.isIntegralNumber }?.asText()?.trim()?.takeIf { it.isNotEmpty() }

    private fun searchKey(text: String) = text.lowercase().replace(DELIMITERS, " ").trim()

    private data class TitleRef(val id: String, val url: String, val key: String)
    private class Timed<T>(val value: T, private val fetched: Long = nanoTime()) {
        fun fresh() = nanoTime() - fetched < TimeUnit.MINUTES.toNanos(10)
    }
    private companion object {
        const val PAGE_SIZE = 12
        val ID = Regex("[A-Za-z0-9_-]+")
        val DELIMITERS = Regex("[^\\p{L}\\p{N}]+")
    }
}

private class RetiredTitle : IOException()
private val guestHttp by lazy {
    OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).followRedirects(false).build()
}

private suspend fun guestGet(url: String): String = withContext(Dispatchers.IO) {
    guestHttp.newCall(Request.Builder().url(url).build()).execute().use { response ->
        if (response.code == 404 || response.code == 410) throw RetiredTitle()
        if (!response.isSuccessful) throw IOException("Cineverse returned HTTP ${response.code}.")
        response.body.string()
    }
}

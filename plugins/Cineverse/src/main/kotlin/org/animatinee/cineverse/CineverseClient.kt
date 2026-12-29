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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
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

    private val sitemapLock = Mutex()
    private val shelfLock = Mutex()
    private val detailSlots = Semaphore(6)
    private var homeCache: Timed<HomeShelf>? = null

    override suspend fun shelfPage(page: Int): CineversePage {
        if (page < 1) return CineversePage(emptyList(), false)
        return shelfLock.withLock {
            // Keep page boundaries stable while a viewer scrolls past the cache lifetime.
            val shelf = homeCache?.takeIf { page > 1 || it.fresh() }?.value
                ?: createShelf().also { homeCache = Timed(it) }
            val rawPage = page - shelf.featuredCount - 1
            val start = rawPage.toLong() * HOME_WINDOW
            if (start >= shelf.refs.size) return@withLock CineversePage(emptyList(), false)
            while (shelf.featured.size < minOf(page, shelf.featuredCount)) {
                shelf.featured += featuredPage(shelf, shelf.featured.size)
            }
            if (rawPage < 0) return@withLock shelf.featured[page - 1]
            val remaining = shelf.refs.drop(shelf.offset).filterNot { it.url in shelf.used }
            if (start >= remaining.size) return@withLock CineversePage(emptyList(), false)
            val end = minOf(start + HOME_WINDOW, remaining.size.toLong()).toInt()
            val titles = previews(remaining.subList(start.toInt(), end))
            // A TV cannot scroll through an empty row. Search still covers the entire sitemap.
            CineversePage(titles, titles.isNotEmpty() && end < remaining.size)
        }
    }

    private suspend fun createShelf(): HomeShelf = coroutineScope {
        val source = async { catalog() }
        val ids = publicFreeShelf().take(MAX_FEATURED_IDS)
        HomeShelf(source.await(), ids.chunked(PAGE_SIZE))
    }

    private suspend fun featuredPage(shelf: HomeShelf, index: Int): CineversePage {
        val seed = shelf.groups.getOrNull(index).orEmpty()
        val checked = readBatch(seed) { id ->
            // The public detail handler accepts the shelf ID in both path fields.
            // The only bookmark returned to CloudStream is the publisher's sitemap URL.
            val item = detailItem("${brand.baseUrl}/details/$id/$id")
            if (item?.text("id") != id) return@readBatch null
            val ref = shelf.byId[item.text("item_id")] ?: return@readBatch null
            val detail = parseDetails(ref, item)
            storeDetail(ref.url, detail)
            ref.url to detail?.title
        }
        var failure = checked.failure
        val seen = shelf.used.toMutableSet()
        val titles = checked.items.filter { seen.add(it.first) }.mapNotNull { it.second }.toMutableList()
        var offset = shelf.offset
        var budget = HOME_WINDOW - seed.size
        while (titles.size < MIN_HOME_TITLES && budget > 0 && offset < shelf.refs.size) {
            val candidates = ArrayList<TitleRef>()
            while (offset < shelf.refs.size && candidates.size < minOf(PAGE_SIZE, budget)) {
                val ref = shelf.refs[offset++]
                if (seen.add(ref.url)) candidates.add(ref)
            }
            val more = previewBatch(candidates)
            titles += more.items
            if (failure == null) failure = more.failure
            budget -= candidates.size
            // A nearly exhausted budget can leave one more full network round for a single card.
            // Leave that unrequested tail for the next page once this shelf has results.
            if (titles.isNotEmpty() && budget < MIN_HOME_TITLES) break
        }
        if (titles.isEmpty()) failure?.let { throw it }
        // Commit cursor and membership only after all requests succeed, so a retry is safe.
        shelf.used = seen
        shelf.offset = offset
        val hasMore = index + 1 < shelf.featuredCount || shelf.refs.drop(offset).any { it.url !in seen }
        return CineversePage(titles, titles.isNotEmpty() && hasMore)
    }

    private suspend fun publicFreeShelf(): List<String> {
        val html = try { fetch(brand.baseUrl) } catch (error: GuestAccessDenied) {
            throw error
        } catch (_: IOException) { return emptyList() }
        val data = Jsoup.parse(html).selectFirst("script#__NEXT_DATA__")?.data() ?: return emptyList()
        val shelves = try {
            mapper.readTree(data)?.at("/props/pageProps/initialState/dmsData/navdata/subCategories")
        } catch (_: IOException) { return emptyList() }
        if (shelves == null || !shelves.isArray) return emptyList()
        return shelves.filter { it.text("type") == "JTV_LEAF" && FREE_WORD.containsMatchIn(it.text("name").orEmpty()) }
            .flatMap { row ->
                val filter = row.text("filter_value") ?: return@flatMap emptyList()
                val ids = try { mapper.readTree(filter)?.text("ids") } catch (_: IOException) { null }
                ids.orEmpty().split(',').map { it.trim() }.filter { SHELF_ID.matches(it) }
            }.distinct()
    }

    override suspend fun search(query: String): List<CineverseTitle> {
        val term = searchKey(query)
        if (term.isBlank()) return emptyList()
        val matches = catalog().filter { it.key.contains(term) }
            .sortedBy { if (it.key == term) 0 else if (it.key.startsWith(term)) 1 else 2 }
        return previews(matches.take(2 * PAGE_SIZE))
    }

    private suspend fun catalog(): List<TitleRef> = sitemapLock.withLock {
        catalogCache?.takeIf { it.fresh() }?.let { return@withLock it.value }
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
        ordered
    }

    private suspend fun previews(refs: List<TitleRef>): List<CineverseTitle> {
        val batch = previewBatch(refs)
        if (batch.items.isEmpty()) batch.failure?.let { throw it }
        return batch.items
    }

    private suspend fun previewBatch(refs: List<TitleRef>) = readBatch(refs) { lookup(it.url)?.title }

    private suspend fun <T, R : Any> readBatch(values: List<T>, read: suspend (T) -> R?): Batch<R> {
        val outcomes = coroutineScope {
            values.map { value ->
                async {
                    try {
                        Result.success(read(value))
                    } catch (error: GuestAccessDenied) {
                        throw error
                    } catch (error: IOException) {
                        Result.failure(error)
                    }
                }
            }.awaitAll()
        }
        return Batch(outcomes.mapNotNull { it.getOrNull() }, outcomes.firstNotNullOfOrNull { it.exceptionOrNull() })
    }

    private suspend fun detailItem(url: String): JsonNode? {
        val html = try { detailSlots.withPermit { fetch(url) } } catch (_: RetiredTitle) { return null }
        val data = Jsoup.parse(html).selectFirst("script#__NEXT_DATA__")?.data()
            ?: throw IOException("${brand.displayName} returned an unreadable title page.")
        return mapper.readTree(data)?.at("/props/pageProps/itemDetailsData")
    }

    override suspend fun lookup(detailUrl: String): CineverseDetails? {
        val ref = reference(detailUrl, "details") ?: return null
        synchronized(detailsCache) { detailsCache[ref.url] }?.takeIf { it.fresh() }?.let { return it.value }
        val result = detailItem(ref.url)?.let { parseDetails(ref, it) }
        storeDetail(ref.url, result)
        return result
    }

    private fun storeDetail(url: String, detail: CineverseDetails?) {
        synchronized(detailsCache) {
            detailsCache[url] = Timed(detail)
            if (detailsCache.size > 96) detailsCache.remove(detailsCache.keys.first())
        }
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
        val title = node.text("title") ?: return null
        return CineverseEpisode(
            id, title,
            season = node.path("season").asInt(-1).takeIf { it >= 0 },
            number = node.path("episode").asInt(-1).takeIf { it >= 0 },
            description = node.text("description") ?: node.text("small_description"),
            posterUrl = image(node.text("thumbnail")),
            durationMinutes = minutes(node),
            watchUrl = CineverseWebView.episodeUrl(brand, id, title),
        )
    }

    private fun reference(value: String, route: String): TitleRef? {
        val uri = secureUri(value) ?: return null
        if (uri.host !in setOf(host, host.removePrefix("www.")) || uri.rawQuery != null) return null
        val rawPath = normalizedPath(uri.rawPath) ?: return null
        val decodedPath = normalizedPath(uri.path) ?: return null
        val parts = rawPath.split('/')
        val decoded = decodedPath.split('/')
        if (parts.size != 4 || decoded.size != 4 || parts[1] != route || !ID.matches(parts[2])) return null
        val slug = decoded[3]
        if (slug.isBlank() || slug in setOf(".", "..") || '\\' in slug || slug.any { it.isISOControl() }) return null
        return TitleRef(parts[2], "${brand.baseUrl}/details/${parts[2]}/${parts[3]}", searchKey(slug))
    }

    private fun normalizedPath(path: String?): String? {
        val value = path ?: return null
        if (!value.startsWith("/") || value.endsWith("//")) return null
        return value.removeSuffix("/")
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

    private data class Batch<T>(val items: List<T>, val failure: Throwable?)
    private class HomeShelf(val refs: List<TitleRef>, val groups: List<List<String>>) {
        val byId = refs.associateBy { it.id }
        val featuredCount = maxOf(1, groups.size)
        val featured = mutableListOf<CineversePage>()
        var used = emptySet<String>()
        var offset = 0
    }
    private data class TitleRef(val id: String, val url: String, val key: String)
    private class Timed<T>(val value: T, private val fetched: Long = nanoTime()) {
        fun fresh() = nanoTime() - fetched < TimeUnit.MINUTES.toNanos(10)
    }
    private companion object {
        const val PAGE_SIZE = 12
        const val HOME_WINDOW = 2 * PAGE_SIZE
        const val MIN_HOME_TITLES = 6
        const val MAX_FEATURED_IDS = 2 * PAGE_SIZE
        val FREE_WORD = Regex("""\bfree\b""", RegexOption.IGNORE_CASE)
        val SHELF_ID = Regex("[0-9a-fA-F]{24}")
        val ID = Regex("[A-Za-z0-9_-]+")
        val DELIMITERS = Regex("[^\\p{L}\\p{N}]+")
    }
}

private class RetiredTitle : IOException()
private class GuestAccessDenied(status: Int) : IOException("Cineverse declined guest access (HTTP $status).")
private val guestHttp by lazy {
    OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).followRedirects(false).build()
}

private suspend fun guestGet(url: String): String = withContext(Dispatchers.IO) {
    guestHttp.newCall(Request.Builder().url(url).build()).execute().use { response ->
        if (response.code == 404 || response.code == 410) throw RetiredTitle()
        if (response.code == 401 || response.code == 403) throw GuestAccessDenied(response.code)
        if (!response.isSuccessful) throw IOException("Cineverse returned HTTP ${response.code}.")
        response.body.string()
    }
}

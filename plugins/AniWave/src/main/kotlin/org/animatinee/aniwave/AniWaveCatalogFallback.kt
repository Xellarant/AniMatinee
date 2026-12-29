// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

/** Recover an exact catalog identity and actual aired records, never a guessed episode count. */
internal class AniWaveCatalogFallback(
    private val origin: String,
    private val postJson: suspend (String, String) -> String,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val clock: () -> Long = ::aniWaveElapsedMillis,
) {
    private data class Cached(val time: Long, val detail: AniWaveCxDetail)
    private val cache = LinkedHashMap<Int, Cached>()
    private val lock = Mutex()
    private val mapper = ObjectMapper()
    private val url = "$origin/api/anilist"

    suspend fun detail(id: Int): AniWaveCxDetail = withTimeoutOrNull(20_000) {
        lock.withLock {
            cache[id]?.takeIf { (clock() - it.time).coerceAtLeast(0) < TimeUnit.MINUTES.toMillis(15) }?.let {
                return@withLock it.detail
            }
            val media = page(id, 1)
            val titles = listOfNotNull(media.path("title").plain("english"), media.path("title").plain("romaji"),
                media.path("title").plain("native")).distinct()
            val title = titles.firstOrNull() ?: fail(AniWaveProblem.METADATA_MISSING)
            val format = media.plain("format")?.takeIf { it in FORMATS } ?: fail(AniWaveProblem.INVALID)
            val records = mutableListOf<AniWaveCxEpisode>()
            val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
            fun episodes(node: JsonNode) {
                val nodes = node.path("airingSchedule").path("nodes")
                if (!nodes.isArray || nodes.size() > 50) fail(AniWaveProblem.INVALID)
                for (entry in nodes) {
                    val number = entry.positiveInt("episode") ?: continue
                    val at = entry.path("airingAt").takeIf { it.isIntegralNumber && it.canConvertToLong() }?.longValue()
                        ?.takeIf { it > 0 && it <= nowMillis() / 1000 } ?: continue
                    records += AniWaveCxEpisode(number, null, null, null, date.format(Date(at * 1000)))
                }
            }
            episodes(media)
            var next = hasNext(media)
            var pageNumber = 1
            while (next && pageNumber < 4) {
                val more = page(id, ++pageNumber)
                if (more.plain("format") != format || more.path("title") != media.path("title")) fail(AniWaveProblem.METADATA_ID)
                episodes(more)
                next = hasNext(more)
            }
            val released = if (media.plain("status") == "NOT_YET_RELEASED") emptyList() else records.distinct()
                .groupBy { it.number }.values.mapNotNull { it.singleOrNull() }.sortedBy { it.number }
            val slug = title.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')
            val card = AniWaveCxCard(id, title, "$origin/watch/${if (slug.isEmpty()) "$id" else "$slug-$id"}/ep-1",
                media.path("coverImage").image("extraLarge") ?: media.path("coverImage").image("large"), format,
                media.path("startDate").positiveInt("year"), titles)
            val notice = when {
                released.isEmpty() -> "AniWave's detailed listing is unavailable. Title information was recovered, but no aired episode records were found."
                next -> "AniWave's detailed listing is unavailable. Showing ${released.size} aired episodes from AniList; more may exist."
                else -> "AniWave's detailed listing is unavailable. Showing aired episode records from AniList."
            }
            val result = AniWaveCxDetail(card, media.plain("description"), media.image("bannerImage"), card.year,
                media.path("genres").filter { it.isTextual }.map { it.asText() }, media.positiveInt("duration"), released,
                media.positiveInt("idMal"), media.positiveInt("averageScore")?.takeIf { it <= 100 }?.div(10.0),
                catalogFallbackNotice = notice)
            cache[id] = Cached(clock(), result)
            if (cache.size > 48) cache.remove(cache.keys.first())
            result
        }
    } ?: fail(AniWaveProblem.TIMEOUT)

    private suspend fun page(id: Int, page: Int): JsonNode {
        val request = mapper.createObjectNode().apply {
            put("query", QUERY)
            putObject("variables").put("id", id).put("page", page)
        }
        val raw = aniWaveFetch(AniWaveStage.METADATA, url) { postJson(url, request.toString()) }
        if (raw.length > 256 * 1024) fail(AniWaveProblem.INVALID)
        val root = try { mapper.readTree(raw) } catch (_: Exception) { fail(AniWaveProblem.INVALID) }
        if (root == null || root.path("errors").let { it.isArray && !it.isEmpty }) fail(AniWaveProblem.METADATA_MISSING)
        val media = root.path("data").path("Media")
        if (!media.isObject) fail(AniWaveProblem.METADATA_MISSING)
        if (media.positiveInt("id") != id) fail(AniWaveProblem.METADATA_ID)
        return media
    }

    private fun fail(problem: AniWaveProblem): Nothing = throw AniWaveRequestException(
        AniWaveFailure.at(AniWaveStage.METADATA, url, problem))

    private fun hasNext(media: JsonNode): Boolean = media.path("airingSchedule").path("pageInfo").path("hasNextPage")
        .takeIf { it.isBoolean }?.booleanValue() ?: fail(AniWaveProblem.INVALID)

    private fun JsonNode.plain(field: String): String? = get(field)?.takeIf { it.isTextual }?.textValue()
        ?.let { Jsoup.parseBodyFragment(it).text().trim().ifEmpty { null } }
    private fun JsonNode.image(field: String): String? = get(field)?.takeIf { it.isTextual }?.textValue()
        ?.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null }?.toString()
    private fun JsonNode.positiveInt(field: String): Int? = get(field)?.takeIf { it.isIntegralNumber && it.canConvertToInt() }
        ?.intValue()?.takeIf { it > 0 }

    private companion object {
        val FORMATS = setOf("TV", "TV_SHORT", "MOVIE", "OVA", "ONA", "SPECIAL")
        val QUERY = """
            query (${'$'}id: Int!, ${'$'}page: Int!) {
              Media(id: ${'$'}id, type: ANIME) {
                id idMal format status title { english romaji native }
                description(asHtml: false) duration averageScore genres
                startDate { year } coverImage { extraLarge large } bannerImage
                airingSchedule(notYetAired: false, page: ${'$'}page, perPage: 50) {
                  pageInfo { hasNextPage } nodes { episode airingAt }
                }
              }
            }
        """.trimIndent()
    }
}

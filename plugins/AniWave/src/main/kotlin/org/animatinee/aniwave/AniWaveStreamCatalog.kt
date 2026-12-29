// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

private val streamWatchPath = Regex("""/watch/([a-z0-9]+(?:-[a-z0-9]+)*-([1-9][0-9]*))(?:/ep-([1-9][0-9]*))?""")

internal data class AniWaveStreamWatch(val url: String, val slug: String, val id: Int, val number: Int?, val edition: String)

internal fun streamWatch(value: String): AniWaveStreamWatch? {
    val url = aniWaveUrl(value)?.takeIf { it.host == "aniwaves.stream" } ?: return null
    val path = streamWatchPath.matchEntire(url.encodedPath) ?: return null
    val id = path.groupValues[2].toIntOrNull() ?: return null
    val number = path.groups[3]?.value?.let { it.toIntOrNull() ?: return null }
    val edition = url.fragment ?: "all"
    if (edition !in setOf("all", "sub", "dub")) return null
    val slug = path.groupValues[1]
    return AniWaveStreamWatch("https://aniwaves.stream/watch/$slug", slug, id, number, edition)
}

internal data class AniWaveStreamTitle(
    val title: String,
    val year: Int,
    val format: String,
    val episodes: Set<Int>,
)

internal data class AniWaveStreamCard(
    val title: String,
    val url: String,
    val poster: String?,
    val kind: AniWaveKind,
)

internal data class AniWaveStreamServer(
    val url: String,
    val label: String?,
    val dubbed: Boolean?,
)

internal data class AniWaveStreamEpisode(
    val url: String,
    val number: Int,
    val title: String?,
    val servers: List<AniWaveStreamServer>,
)

internal data class AniWaveStreamDetail(
    val card: AniWaveStreamCard,
    val plot: String?,
    val year: Int?,
    val tags: List<String>,
    val episodes: List<AniWaveStreamEpisode>,
)

internal fun streamEpisodeBookmark(url: String, edition: String): String =
    url.toHttpUrlOrNull()?.newBuilder()
        ?.fragment(edition.takeUnless { it == "all" })
        ?.build()
        ?.toString()
        ?: url

/** Reads the public title metadata only. Embedded players and scripts are not requested. */
internal class AniWaveStreamCatalog(private val get: suspend (String) -> String) {
    suspend fun home(page: Int): Pair<List<AniWaveStreamCard>, Boolean> =
        listing(if (page <= 1) "https://aniwaves.stream/home" else "https://aniwaves.stream/home?page=$page")

    suspend fun search(query: String): List<AniWaveStreamCard> {
        val term = URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
        return listing("https://aniwaves.stream/search?keyword=$term").first
    }

    private suspend fun listing(url: String): Pair<List<AniWaveStreamCard>, Boolean> {
        val doc = Jsoup.parse(get(url), url)
        val list = doc.select("#list-items .item")
        val cards = list.mapNotNull { item ->
            val link = item.selectFirst("a[href]") ?: return@mapNotNull null
            val href = absolute(link, url) ?: return@mapNotNull null
            val title = item.selectFirst(".name, .d-title, .title")?.text()?.trim()
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val kind = streamKind(item.selectFirst(".meta .right, .type")?.text()) ?: return@mapNotNull null
            val poster: String? = item.selectFirst("img[src]")?.let { image: Element ->
                absoluteAttr(image, "src", url)
            }
            AniWaveStreamCard(title, href, poster, kind)
        }.distinctBy { it.url }
        val next = doc.selectFirst("a[rel=next], .pagination a.next[href]") != null
        return cards to next
    }

    suspend fun fullDetail(watch: AniWaveStreamWatch): AniWaveStreamDetail? {
        val pageUrl = episodePageUrl(watch)
        val doc = Jsoup.parse(get(pageUrl), pageUrl)
        val root = doc.select("#watch-page").singleOrNull() ?: return null
        if (root.attr("data-id").toIntOrNull() != watch.id || root.attr("data-slug") != watch.slug) return null
        root.attr("data-ep").toIntOrNull()?.let { pageNumber ->
            if (watch.number != null && pageNumber != watch.number) return null
        }
        val title = root.selectFirst("#w-info h1.title, #w-info .d-title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() } ?: return null
        val fields = root.select("#w-info .bmeta .meta > div").mapNotNull { field ->
            val key = field.ownText().trim().removeSuffix(":")
            val value = field.selectFirst("span")?.text()?.trim() ?: return@mapNotNull null
            key to value
        }.toMap()
        val episodes = root.select("#w-episodes a[href][data-num]").mapNotNull { row ->
            val number = row.attr("data-num").toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            val episodeUrl = absolute(row, watch.url) ?: return@mapNotNull null
            val servers = if (watch.number == null || number == watch.number) {
                root.select("#w-servers li[data-url], #w-servers [data-url]").mapNotNull { server ->
                    val frame = safeUrl(server.attr("data-url"), pageUrl) ?: return@mapNotNull null
                    val type = server.attr("data-type").lowercase().takeIf { it == "sub" || it == "dub" }
                    AniWaveStreamServer(
                        frame,
                        server.text().trim().takeIf { it.isNotBlank() },
                        when (type) {
                            "dub" -> true
                            "sub" -> false
                            else -> null
                        },
                    )
                }.filter { server ->
                    watch.edition == "all" || server.dubbed == (watch.edition == "dub")
                }.distinctBy { it.url }
            } else emptyList()
            AniWaveStreamEpisode(episodeUrl, number, row.text().trim().takeIf { it.isNotBlank() }, servers)
        }.distinctBy { it.url }.sortedBy { it.number }
        val format = streamKind(fields["Type"]) ?: return null
        val poster: String? = root.selectFirst("#w-info img[src]")?.let { image: Element ->
            absoluteAttr(image, "src", watch.url)
        }
        return AniWaveStreamDetail(
            AniWaveStreamCard(
                title, watch.url, poster,
                format,
            ),
            root.selectFirst("#w-info .description, #w-info .synopsis, #w-info .desc")?.text()
                ?.trim()?.takeIf { it.isNotBlank() },
            listOf(fields["Premiered"], fields["Date aired"]).firstNotNullOfOrNull { YEAR.find(it.orEmpty())?.value?.toIntOrNull() },
            root.select("#w-info .genres a, #w-info .genre a").eachText(),
            episodes,
        )
    }

    suspend fun detail(watch: AniWaveStreamWatch): AniWaveStreamTitle? {
        val pageUrl = episodePageUrl(watch)
        val page = Jsoup.parse(get(pageUrl), pageUrl)
        val root = page.select("#watch-page").singleOrNull() ?: return null
        if (root.attr("data-id").toIntOrNull() != watch.id || root.attr("data-slug") != watch.slug) return null
        root.attr("data-ep").toIntOrNull()?.let { pageNumber ->
            if (watch.number != null && pageNumber != watch.number) return null
        }
        val info = root.select("#w-info .binfo .info").singleOrNull() ?: return null
        val title = info.select("h1.title").singleOrNull()?.text()?.takeIf { it.isNotBlank() } ?: return null
        val fields = info.select(".bmeta > .meta > div").mapNotNull { field ->
            val label = field.ownText().trim().removeSuffix(":")
            val value = field.selectFirst("span")?.text() ?: return@mapNotNull null
            label to value
        }.toMap()
        val format = when (fields["Type"]) {
            "TV" -> "TV"
            "Movie" -> "MOVIE"
            "OVA" -> "OVA"
            "ONA" -> "ONA"
            "Special", "TV Special" -> "SPECIAL"
            else -> return null
        }
        val premiered = fields["Premiered"]?.let { YEAR.find(it)?.value?.toIntOrNull() }
        val aired = fields["Date aired"]?.let { YEAR.find(it)?.value?.toIntOrNull() }
        if (premiered != null && aired != null && premiered != aired) return null
        val year = premiered ?: aired ?: return null
        val episodes = root.select("#w-episodes .episodes a[href][data-num]").mapNotNull { row ->
            val number = row.attr("data-num").toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            // Validate the original URI: Jsoup's absUrl can discard credentials.
            val linkedUrl = try {
                URI(row.baseUri()).resolve(URI(row.attr("href"))).toString()
            } catch (_: URISyntaxException) { return@mapNotNull null }
            val linked = streamWatch(linkedUrl) ?: return@mapNotNull null
            number.takeIf { linked.id == watch.id && linked.slug == watch.slug && linked.number == number }
        }.groupingBy { it }.eachCount().filterValues { it == 1 }.keys
        if (watch.number != null && watch.number !in episodes) return null
        return AniWaveStreamTitle(title, year, format, episodes)
    }

    private companion object {
        val YEAR = Regex("""\b(?:19|20)\d{2}\b""")

        fun episodePageUrl(watch: AniWaveStreamWatch): String =
            watch.number?.let { "${watch.url}/ep-$it" } ?: watch.url

        fun streamKind(value: String?): AniWaveKind? = when (value?.trim()?.lowercase()) {
            "tv" -> AniWaveKind.ANIME
            "movie" -> AniWaveKind.MOVIE
            "tv special", "special", "ova", "ona" -> AniWaveKind.OVA
            else -> null
        }

        fun safeUrl(value: String, base: String): String? = try {
            val uri = URI(base).resolve(URI(value))
            uri.takeIf {
                it.scheme.equals("https", true) && it.host != null &&
                    it.port in listOf(-1, 443) && it.rawUserInfo == null && it.rawFragment == null
            }?.toString()
        } catch (_: URISyntaxException) {
            null
        }

        fun absolute(element: Element, base: String): String? = absoluteAttr(element, "href", base)

        fun absoluteAttr(element: Element, attribute: String, base: String): String? =
            safeUrl(element.attr(attribute), base)
    }
}

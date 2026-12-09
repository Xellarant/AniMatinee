// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

internal enum class AniWaveKind { ANIME, MOVIE, OVA }

internal data class AniWaveCard(
    val title: String,
    val url: String,
    val poster: String?,
    val kind: AniWaveKind,
    val dubbed: Boolean? = null,
)

internal data class AniWavePage(val cards: List<AniWaveCard>, val hasNext: Boolean)

internal data class AniWaveEpisode(
    val url: String,
    val number: Int?,
    val title: String?,
    val poster: String?,
    val dubbed: Boolean? = null,
)

internal data class AniWaveDetail(
    val card: AniWaveCard,
    val plot: String?,
    val year: Int?,
    val tags: List<String>,
    val episodes: List<AniWaveEpisode>,
    val durationMinutes: Int? = null,
)

internal class AniWaveCatalog(baseUrl: String, private val get: suspend (String) -> String) {
    private val base = baseUrl.trimEnd('/')
    private val origin = URI(base)

    suspend fun home(page: Int): AniWavePage {
        if (page < 1) return AniWavePage(emptyList(), false)
        // The homepage's “Latest Release → View All” links to this series archive.
        // Its Next link carries the same filters and a one-based page parameter.
        val pageParam = if (page == 1) "" else "page=$page&"
        return listing("$base/series/?${pageParam}status=&type=&order=update")
    }

    suspend fun search(query: String): List<AniWaveCard> {
        if (query.isBlank()) return emptyList()
        val term = URLEncoder.encode(query.trim(), "UTF-8")
        return listing("$base/?s=$term").cards
    }

    private suspend fun listing(url: String): AniWavePage {
        val doc = Jsoup.parse(get(url), url)
        val list = doc.selectFirst(".postbody .listupd")
            ?: throw IOException("AniWave did not return its title list.")
        val entries = list.select("article.bs .bsx > a[href]")
        if (entries.isEmpty() && list.selectFirst("h3")?.text() != "Not Found") {
            throw IOException("AniWave returned an unrecognized title list.")
        }
        val cards = entries.mapNotNull { link ->
            val titleUrl = seriesUrl(link.absUrl("href")) ?: return@mapNotNull null
            val title = link.selectFirst(".tt h2")?.text()?.takeIf(String::isNotBlank)
                ?: return@mapNotNull null
            val kind = kind(link.selectFirst(".typez")?.text()) ?: return@mapNotNull null
            if (link.selectFirst(".epx")?.text().equals("Upcoming", ignoreCase = true)) return@mapNotNull null
            AniWaveCard(title, titleUrl, poster(link), kind, dubStatus(link.selectFirst(".sb")?.text()))
        }.distinctBy { it.url }
        val next = doc.selectFirst(".postbody .hpage a.r[href]")?.absUrl("href")
        return AniWavePage(cards, next != null && siteUri(next)?.path == "/series/")
    }

    suspend fun detail(url: String): AniWaveDetail? {
        val titleUrl = seriesUrl(url) ?: return null
        val doc = Jsoup.parse(get(titleUrl), titleUrl)
        val info = doc.selectFirst(".postbody .bigcontent") ?: return null
        val title = info.selectFirst(".infox h1.entry-title")?.text()?.takeIf(String::isNotBlank) ?: return null
        val fields = info.select(".spe > span").mapNotNull { field ->
            val key = field.selectFirst("b")?.text() ?: return@mapNotNull null
            key.removeSuffix(":") to field.text().removePrefix(key).trim()
        }.toMap()
        val kind = kind(fields["Type"]) ?: return null
        val poster = info.selectFirst(".thumb")?.let(::poster)
        val episodes = doc.select(".eplister > ul > li > a[href]").mapNotNull { link ->
            val episodeUrl = siteUri(link.absUrl("href"))?.takeIf { WATCH_PATH.matches(it.path) }
                ?: return@mapNotNull null
            val name = link.selectFirst(".epl-title")?.text()?.takeIf(String::isNotBlank)
            val number = link.selectFirst(".epl-num")?.text()?.toIntOrNull()
            AniWaveEpisode(episodeUrl.toString(), number, name, poster, dubStatus(name))
        }.distinctBy { it.url }.asReversed() // The publisher lists newest first, including fractional specials.

        return AniWaveDetail(
            card = AniWaveCard(title, titleUrl, poster, kind, episodes.map { it.dubbed }.distinct().singleOrNull()),
            plot = doc.selectFirst(".postbody .synp .entry-content")?.text()?.takeIf(String::isNotBlank),
            year = fields["Released"]?.let { YEAR.find(it)?.value?.toIntOrNull() },
            tags = info.select(".genxed a").eachText().distinct(),
            episodes = episodes,
            durationMinutes = fields["Duration"]?.let { duration ->
                val hours = HOURS.find(duration)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val minutes = MINUTES.find(duration)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                (hours * 60 + minutes).takeIf { it > 0 }
            },
        )
    }

    private fun poster(container: Element): String? =
        container.selectFirst("img[src]")?.absUrl("src")?.let(::siteUri)?.toString()

    private fun seriesUrl(value: String): String? = siteUri(value)
        ?.takeIf { SERIES_PATH.matches(it.path) && it.rawQuery == null }
        ?.toString()?.trimEnd('/')?.plus("/")

    private fun siteUri(value: String): URI? {
        val uri = try { URI(value) } catch (_: URISyntaxException) { return null }
        return uri.takeIf {
            it.scheme.equals("https", true) && it.host.equals(origin.host, true) &&
                it.port == origin.port && it.rawUserInfo == null && it.rawFragment == null
        }
    }

    private fun kind(label: String?): AniWaveKind? = when (label?.trim()) {
        "Anime" -> AniWaveKind.ANIME
        "Movie" -> AniWaveKind.MOVIE
        "Special", "OVA" -> AniWaveKind.OVA
        else -> null
    }

    private fun dubStatus(label: String?): Boolean? = when {
        label == null -> null
        DUB.containsMatchIn(label) -> true
        SUB.containsMatchIn(label) -> false
        else -> null
    }

    private companion object {
        val SERIES_PATH = Regex("""/series/(?!\.{1,2}/?$)[^/]+/?""")
        val WATCH_PATH = Regex("""/(?!\.{1,2}/?$)[^/]+/?""")
        val YEAR = Regex("""\b\d{4}\b""")
        val HOURS = Regex("""(\d+)\s*hr""")
        val MINUTES = Regex("""(\d+)\s*min""")
        val DUB = Regex("""\bdub(?:bed)?\s*$""", RegexOption.IGNORE_CASE)
        val SUB = Regex("""\bsub(?:bed)?\s*$""", RegexOption.IGNORE_CASE)
    }
}

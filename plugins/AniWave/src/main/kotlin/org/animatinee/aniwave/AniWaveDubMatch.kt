// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.net.URI
import java.net.URISyntaxException
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import org.jsoup.Jsoup

internal data class AniWaveSavedEpisode(val seriesUrl: String, val number: Int, val dubbed: Boolean)

internal class AniWaveDubMatch(
    private val search: suspend (String) -> List<AniWaveCxCard>,
    private val detail: suspend (String) -> AniWaveCxDetail?,
) {
    private data class Label(val title: String, val dubbed: Boolean?)
    private data class EpisodeLabel(val series: Label, val number: Int)
    private data class Identity(val url: String, val label: Label, val year: Int?)
    private data class Cached(val time: Long, val series: AniWaveCxDetail)
    private val matches = LinkedHashMap<Identity, Cached>(16, 0.75f, true)

    suspend fun series(legacy: AniWaveDetail): AniWaveCxDetail? {
        val label = seriesLabel(legacy) ?: return null
        val title = label.title
        val identity = Identity(legacy.card.url, label, legacy.year)
        synchronized(matches) {
            matches[identity]?.takeIf { System.nanoTime() - it.time < CACHE_NANOS }?.let { return it.series }
        }
        // These two .si editions and the .cx series were independently verified. Their
        // public catalog identity stays usable when the site's autocomplete is rate-limited.
        val knownSoloSeason = when (legacy.card.url.trimEnd('/')) {
            SOLO_S2_SUB -> label.dubbed == false
            SOLO_S2_DUB -> label.dubbed == true
            else -> false
        }
        return try {
            val known = if (knownSoloSeason) verifiedDetail(SOLO_S2_ID, SOLO_S2_WATCH, title, legacy.year) else null
            val matched = known ?: run {
                val candidate = search(title).filter { sameSeries(title, legacy.year, it) }
                    .distinctBy { it.id }.singleOrNull() ?: return null
                // Both watch URLs would address the same detail endpoint.
                if (knownSoloSeason && candidate.id == SOLO_S2_ID) return null
                verifiedDetail(candidate.id, candidate.url, title, legacy.year) ?: return null
            }
            // Cache catalog identity briefly between adjacent saved episodes. Players resolve afresh.
            synchronized(matches) {
                matches[identity] = Cached(System.nanoTime(), matched)
                if (matches.size > 16) matches.remove(matches.keys.first())
            }
            matched
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The saved .si title remains usable during a .cx catalog outage.
            null
        }
    }

    private suspend fun verifiedDetail(id: Int, url: String, title: String, year: Int?): AniWaveCxDetail? = try {
        detail(url)?.takeIf {
            it.card.id == id && sameSeries(title, year, it.card) && (it.year ?: it.card.year) == year
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    fun episode(
        legacy: AniWaveDetail,
        sourceEpisode: AniWaveEpisode,
        matched: AniWaveCxDetail,
    ): AniWaveCxEpisode? {
        val series = seriesLabel(legacy) ?: return null
        val title = series.title
        if (!sameSeries(title, legacy.year, matched.card) || (matched.year ?: matched.card.year) != legacy.year) return null
        val number = sourceEpisode.number?.takeIf { it > 0 } ?: return null
        if (sourceEpisode.dubbed != series.dubbed || legacy.episodes.singleOrNull { it.number == number } != sourceEpisode) return null
        val record = episodeLabel(sourceEpisode.title.orEmpty()) ?: return null
        if (record.number != number || key(record.series.title) != key(title)) return null
        val declared = record.series.dubbed ?: titleLabel(legacy.card.title)?.dubbed ?: return null
        if (declared != series.dubbed) return null
        return matched.episodes.singleOrNull { it.number == number }?.takeUnless {
            specialEpisode.matches(it.title.orEmpty().trim())
        }
    }

    // A pre-update episode bookmark contains only the watch URL. Use its named series link
    // in the episode header, excluding recommendation links and unverified URL slug guesses.
    fun parentSeries(watchUrl: String, html: String): AniWaveSavedEpisode? {
        if (!sourcePath(watchUrl, watchPath)) return null
        val header = Jsoup.parse(html, watchUrl).select("article .epheader, article .megavid .mvelement").singleOrNull() ?: return null
        val heading = header.selectFirst("h1.entry-title")?.text() ?: return null
        val record = episodeLabel(heading) ?: return null
        val links = if (header.hasClass("epheader")) header.select(".entry-info a[href]") else {
            header.closest("article")?.select(".ts-breadcrumb [itemprop=itemListElement] a[href]") ?: return null
        }
        val parent = links.mapNotNull { link ->
            val label = titleLabel(link.text()) ?: return@mapNotNull null
            val url = link.absUrl("href")
            if (key(label.title) == key(record.series.title) && sourcePath(url, seriesPath)) url to label else null
        }.distinct().singleOrNull() ?: return null
        if (header.hasClass("mvelement")) {
            val allEpisodes = header.select(".naveps .nvsc a[href]").map { it.absUrl("href") }.distinct().singleOrNull()
            if (allEpisodes != parent.first) return null
        }
        val dubbed = record.series.dubbed ?: parent.second.dubbed ?: return null
        if (parent.second.dubbed != null && parent.second.dubbed != dubbed) return null
        return AniWaveSavedEpisode(parent.first, record.number, dubbed)
    }

    fun edition(legacy: AniWaveDetail): Boolean? = seriesLabel(legacy)?.dubbed

    private fun seriesLabel(legacy: AniWaveDetail): Label? {
        if (legacy.card.kind != AniWaveKind.ANIME || legacy.year == null || !sourcePath(legacy.card.url, seriesPath)) return null
        val label = titleLabel(legacy.card.title) ?: return null
        // An unmarked series title needs an explicit, numbered episode edition.
        val dubbed = label.dubbed ?: legacy.episodes.firstNotNullOfOrNull { ep ->
            val record = episodeLabel(ep.title.orEmpty()) ?: return@firstNotNullOfOrNull null
            record.series.dubbed?.takeIf { it == ep.dubbed && record.number == ep.number && key(record.series.title) == key(label.title) }
        } ?: return null
        if (legacy.card.dubbed != null && legacy.card.dubbed != dubbed) return null
        if (legacy.episodes.any { it.dubbed != null && it.dubbed != dubbed }) return null
        return label.copy(dubbed = dubbed)
    }

    private fun sameSeries(title: String, year: Int?, card: AniWaveCxCard): Boolean {
        if (card.id <= 0 || card.format != "TV" || (card.year != null && card.year != year) ||
            audioEdition.containsMatchIn(card.title)
        ) return false
        val wanted = key(title)
        val primary = key(card.title)
        if (primary == wanted) return true
        // A shortened alias shared with a film, sequel or differently titled season is unsafe.
        if (primary.isBlank() || primary.startsWith("$wanted ") || primary.endsWith(" $wanted")) return false
        val sourceQualifiers = qualifiers.findAll(wanted).map { it.value }.toSet()
        if (qualifiers.findAll(primary).any { it.value !in sourceQualifiers }) return false
        return card.aliases.any { key(it) == wanted }
    }

    private fun titleLabel(value: String): Label? {
        val text = value.trim()
        val suffix = editionSuffix.find(text)
        val title = suffix?.let { text.substring(0, it.range.first).trim() } ?: text
        if (key(title).isBlank() || audioEdition.containsMatchIn(title)) return null
        return Label(title, suffix?.let { it.value.contains("dub", ignoreCase = true) })
    }

    private fun episodeLabel(value: String): EpisodeLabel? {
        val match = episodeTitle.matchEntire(value.trim()) ?: return null
        val series = titleLabel(match.groupValues[1]) ?: return null
        val number = match.groupValues[2].toIntOrNull() ?: return null
        val suffix = match.groups[3]?.value?.contains("dub", ignoreCase = true)
        if (suffix != null && series.dubbed != null && suffix != series.dubbed) return null
        return EpisodeLabel(series.copy(dubbed = suffix ?: series.dubbed), number)
    }

    private fun key(value: String): String = nonWord.replace(
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT), " ",
    ).trim()

    private fun sourcePath(value: String, path: Regex): Boolean = try {
        val uri = URI(value)
        uri.scheme == "https" && uri.host == "aniwave.si" && uri.port == -1 && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null && path.matches(uri.rawPath.orEmpty())
    } catch (_: URISyntaxException) {
        false
    }

    private companion object {
        const val SOLO_S2_SUB = "https://aniwave.si/series/solo-leveling-season-2-arise-from-the-shadow"
        const val SOLO_S2_DUB = "https://aniwave.si/series/solo-leveling-season-2-arise-from-the-shadow-dub"
        const val SOLO_S2_ID = 176496
        const val SOLO_S2_WATCH = "https://aniwave.cx/watch/solo-leveling-season-2-arise-from-the-shadow-176496/ep-1"
        const val CACHE_NANOS = 5 * 60 * 1_000_000_000L
        val editionSuffix = Regex("""(?:\s*\((?:english\s+)?(?:dub(?:bed)?|sub(?:bed)?)\)|\s+english\s+(?:dubbed|subbed))$""", RegexOption.IGNORE_CASE)
        val episodeTitle = Regex("""(.+?)\s+Episode\s+([1-9][0-9]*)(?:\s+((?:english\s+)?(?:dub(?:bed)?|sub(?:bed)?)))?""", RegexOption.IGNORE_CASE)
        val specialEpisode = Regex("""(?:special|recap|ova|ona|bonus episode)(?:\s+(?:episode\s+)?[0-9]+)?""", RegexOption.IGNORE_CASE)
        val audioEdition = Regex("""\([^()]*\b(?:dub(?:bed)?|sub(?:bed)?)\)|\s(?:dubbed|subbed)$""", RegexOption.IGNORE_CASE)
        val nonWord = Regex("""[^\p{L}\p{N}]+""")
        val qualifiers = Regex("""\b(?:(?:season|part|cour) (?:\d+|[ivx]+)|\d+(?:st|nd|rd|th) (?:season|part|cour))\b""")
        val watchPath = Regex("""/[\w-]+/?""")
        val seriesPath = Regex("""/series/[\w-]+/?""")
    }
}

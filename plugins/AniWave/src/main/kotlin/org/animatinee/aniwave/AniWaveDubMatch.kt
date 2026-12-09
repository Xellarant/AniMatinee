// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.net.URI
import java.net.URISyntaxException
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import org.jsoup.Jsoup

internal data class AniWaveSavedEpisode(val seriesUrl: String, val number: Int)

internal class AniWaveDubMatch(
    private val search: suspend (String) -> List<AniWaveCxCard>,
    private val detail: suspend (String) -> AniWaveCxDetail?,
) {
    private data class Identity(val url: String, val title: String, val year: Int?)
    private data class Cached(val time: Long, val series: AniWaveCxDetail)
    private val matches = LinkedHashMap<Identity, Cached>(16, 0.75f, true)

    suspend fun series(legacy: AniWaveDetail): AniWaveCxDetail? {
        val title = seriesTitle(legacy) ?: return null
        val identity = Identity(legacy.card.url, title, legacy.year)
        synchronized(matches) {
            matches[identity]?.takeIf { System.nanoTime() - it.time < CACHE_NANOS }?.let { return it.series }
        }
        return try {
            val candidate = search(title).filter { sameSeries(title, legacy.year, it) }
                .distinctBy { it.id }.singleOrNull() ?: return null
            detail(candidate.url)?.takeIf {
                it.card.id == candidate.id && sameSeries(title, legacy.year, it.card) &&
                    (it.year ?: it.card.year) == legacy.year
            }?.also {
                // Cache catalog identity briefly between adjacent saved episodes. Players resolve afresh.
                synchronized(matches) {
                    matches[identity] = Cached(System.nanoTime(), it)
                    if (matches.size > 16) matches.remove(matches.keys.first())
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The saved .si title remains usable during a .cx catalog outage.
            null
        }
    }

    fun episode(
        legacy: AniWaveDetail,
        sourceEpisode: AniWaveEpisode,
        matched: AniWaveCxDetail,
    ): AniWaveCxEpisode? {
        val title = seriesTitle(legacy) ?: return null
        if (!sameSeries(title, legacy.year, matched.card) || (matched.year ?: matched.card.year) != legacy.year) return null
        val number = sourceEpisode.number?.takeIf { it > 0 } ?: return null
        if (sourceEpisode.dubbed != true || legacy.episodes.singleOrNull { it.number == number } != sourceEpisode) return null
        val label = episodeTitle.matchEntire(sourceEpisode.title.orEmpty()) ?: return null
        if (label.groupValues[2].toIntOrNull() != number ||
            key(dubTitle(label.groupValues[1]) ?: label.groupValues[1]) != key(title)
        ) return null
        return matched.episodes.singleOrNull { it.number == number }?.takeUnless {
            specialEpisode.matches(it.title.orEmpty().trim())
        }
    }

    // A pre-update episode bookmark contains only the watch URL. Use its named series link
    // in the episode header, excluding recommendation links and unverified URL slug guesses.
    fun parentSeries(watchUrl: String, html: String): AniWaveSavedEpisode? {
        if (!sourcePath(watchUrl, watchPath)) return null
        val header = Jsoup.parse(html, watchUrl).select("article .epheader").singleOrNull() ?: return null
        val heading = header.selectFirst("h1.entry-title")?.text() ?: return null
        val label = episodeTitle.matchEntire(heading) ?: return null
        val number = label.groupValues[2].toIntOrNull() ?: return null
        val title = dubTitle(label.groupValues[1]) ?: return null
        val parent = header.select(".entry-info a[href]").filter { link ->
            dubTitle(link.text())?.let(::key) == key(title) && sourcePath(link.absUrl("href"), seriesPath)
        }.map { it.absUrl("href") }.distinct().singleOrNull() ?: return null
        return AniWaveSavedEpisode(parent, number)
    }

    private fun seriesTitle(legacy: AniWaveDetail): String? {
        if (legacy.card.kind != AniWaveKind.ANIME || legacy.card.dubbed == false || legacy.year == null ||
            !sourcePath(legacy.card.url, seriesPath)
        ) return null
        return dubTitle(legacy.card.title)?.takeIf { key(it).isNotEmpty() }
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

    private fun dubTitle(value: String): String? =
        dubSuffix.find(value.trim())?.let { value.trim().substring(0, it.range.first).trim().takeIf(String::isNotBlank) }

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
        const val CACHE_NANOS = 5 * 60 * 1_000_000_000L
        val dubSuffix = Regex("""\s*\((?:english\s+)?dub(?:bed)?\)$""", RegexOption.IGNORE_CASE)
        val episodeTitle = Regex("""(.+?)\s+Episode\s+([1-9][0-9]*)(?:\s+English\s+Dubbed)?""", RegexOption.IGNORE_CASE)
        val specialEpisode = Regex("""(?:special|recap|ova|ona|bonus episode)(?:\s+(?:episode\s+)?[0-9]+)?""", RegexOption.IGNORE_CASE)
        val audioEdition = Regex("""\([^()]*\b(?:dub(?:bed)?|sub(?:bed)?)\)|\s(?:dubbed|subbed)$""", RegexOption.IGNORE_CASE)
        val nonWord = Regex("""[^\p{L}\p{N}]+""")
        val qualifiers = Regex("""\b(?:(?:season|part|cour) (?:\d+|[ivx]+)|\d+(?:st|nd|rd|th) (?:season|part|cour))\b""")
        val watchPath = Regex("""/[\w-]+/?""")
        val seriesPath = Regex("""/series/[\w-]+/?""")
    }
}

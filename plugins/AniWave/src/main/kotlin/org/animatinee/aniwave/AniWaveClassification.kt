// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.Actor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.Jsoup

// Use only the explicit MyAnimeList ID returned by the catalog. Never infer age from a score or genre.
internal class AniWaveClassification(private val get: suspend (String) -> String) {
    private data class Listing(val rating: String?, val score: Double?, val cast: List<AniWaveCredit>)
    private data class Cached(val until: Long, val listing: Listing?)
    private val cache = LinkedHashMap<Int, Cached>()
    private val lock = Mutex()

    suspend fun supplement(detail: AniWaveCxDetail): AniWaveCxDetail {
        val id = detail.malId ?: return detail
        if (detail.ageRating != null && detail.cast.isNotEmpty()) return detail
        val listing = withTimeoutOrNull(5_000) {
            lock.withLock {
                cache[id]?.takeIf { it.until > aniWaveElapsedMillis() }?.let { return@withLock it.listing }
                val result = try {
                    parse(id, get("https://myanimelist.net/anime/$id"))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                cache[id] = Cached(aniWaveElapsedMillis() + if (result == null) 60_000 else 3_600_000, result)
                if (cache.size > 48) cache.remove(cache.keys.first())
                result
            }
        } ?: return detail
        return detail.copy(
            ageRating = detail.ageRating ?: listing.rating,
            rating = detail.rating ?: listing.score,
            cast = detail.cast.ifEmpty { listing.cast },
        )
    }

    private fun parse(id: Int, html: String): Listing? {
        val doc = Jsoup.parse(html)
        val canonical = doc.selectFirst("link[rel=canonical]")?.attr("href") ?: return null
        if (!canonical.startsWith("https://myanimelist.net/anime/$id/")) return null
        val rating = doc.select("span.dark_text").firstOrNull { it.text() == "Rating:" }
            ?.parent()?.ownText()?.substringBefore(" - ")?.trim()
            ?.takeIf { it in setOf("G", "PG", "PG-13", "R", "R+", "Rx") }
        val cast = doc.select("h3.h3_characters_voice_actors > a[href*=/character/]").mapNotNull { link ->
            val cell = link.closest("td") ?: return@mapNotNull null
            if (cell.selectFirst("small")?.text() != "Main") return@mapNotNull null
            val voices = cell.nextElementSibling() ?: return@mapNotNull null
            val voice = voices.select("a[href*=/people/]").firstOrNull {
                it.text().isNotBlank() && it.parent()?.selectFirst("small")?.text() == "Japanese"
            } ?: return@mapNotNull null
            if (link.text().isBlank()) return@mapNotNull null
            AniWaveCredit(Actor(link.text(), null), Actor(voice.text(), null), null)
        }.take(10)
        val score = doc.selectFirst("[itemprop=ratingValue]")?.text()?.toDoubleOrNull()?.takeIf { it > 0 && it <= 10 }
        return Listing(rating, score, cast)
    }
}

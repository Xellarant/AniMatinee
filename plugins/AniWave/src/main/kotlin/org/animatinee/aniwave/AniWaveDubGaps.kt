// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal class AniWaveDubGaps(private val hasDub: suspend (Int, Int, String) -> Boolean) {
    private val permits = Semaphore(3)
    private val ready = LinkedHashMap<Pair<Int, Int>, Long>(16, 0.75f, true)

    suspend fun additions(
        legacy: AniWaveDetail,
        matched: AniWaveCxDetail,
        alignedNumbers: Map<String, Int>,
    ): List<AniWaveCxEpisode> {
        if (legacy.card.kind != AniWaveKind.ANIME || matched.card.format != "TV" || legacy.episodes.isEmpty()) return emptyList()
        val originals = legacy.episodes.map { ep ->
            val number = ep.number ?: return emptyList()
            if (ep.dubbed != true || number <= 0 || alignedNumbers[ep.url] != number) return emptyList()
            number
        }
        if (originals.zipWithNext().any { (a, b) -> a >= b }) return emptyList()
        val listed = originals.toSet()
        val missing = matched.episodes.filter { it.number !in listed && !special.matches(it.title.orEmpty().trim()) }
        if (missing.isEmpty() || missing.size > MAX_GAP) return emptyList()

        // Each of these five publisher-labeled dub editions returned native HLS on 2026-12-09.
        // Keep only records still listed by this exact matched season. Playback always resolves again.
        val known = if (matched.card.id == 176496 && matched.year == 2025 && legacy.year == 2025 &&
            legacy.card.url.trimEnd('/') == "https://aniwave.si/series/solo-leveling-season-2-arise-from-the-shadow-dub"
        ) soloDubs else emptySet()
        fun confirmed(number: Int) = number in known || cached(matched.card.id to number)
        val pending = missing.filterNot { confirmed(it.number) }
        if (pending.isNotEmpty()) {
            // Preserve each completed success if the rest of the optional lookup exceeds its budget.
            withTimeoutOrNull(12_000L) {
                pending.map { ep -> async { check(matched.card, ep.number) } }.awaitAll()
            }
        }
        return missing.filter { confirmed(it.number) }
    }

    private suspend fun check(card: AniWaveCxCard, number: Int) {
        val key = card.id to number
        permits.withPermit {
            if (cached(key)) return
            val playable = try {
                hasDub(card.id, number, card.title)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (playable) synchronized(ready) {
                ready[key] = System.nanoTime()
                if (ready.size > 256) ready.remove(ready.keys.first())
            }
        }
    }

    private fun cached(key: Pair<Int, Int>) = synchronized(ready) {
        ready[key]?.let { System.nanoTime() - it < TimeUnit.MINUTES.toNanos(10) } == true
    }

    private companion object {
        const val MAX_GAP = 8
        val soloDubs = setOf(9, 10, 11, 12, 13)
        val special = Regex("""(?:recap|special|ova|ona|oad|bonus|extra|trailer|preview)(?:\s+episode)?(?:\s+\d+)?""", RegexOption.IGNORE_CASE)
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** Enrich small edition lists without probing an entire long-running series. */
internal class AniWaveAudioCatalog(
    private val fetch: suspend (Int, Int) -> AniWaveCxAudio?,
    private val clock: () -> Long = ::aniWaveElapsedMillis,
    private val budgetMillis: Long = 8_000,
) {
    private data class Cached(val at: Long, val audio: AniWaveCxAudio)
    private val cache = LinkedHashMap<Pair<Int, Int>, Cached>()
    private val gate = Mutex()
    private val permits = Semaphore(3)

    suspend fun check(id: Int, numbers: List<Int>, requested: Int): Map<Int, AniWaveCxAudio> {
        val result = java.util.concurrent.ConcurrentHashMap<Int, AniWaveCxAudio>()
        val candidates = numbers.distinct().filter { it > 0 }.let {
            if (it.size <= 24) it else it.filter { number -> number == requested }
        }.sortedBy { if (it == requested) 0 else 1 }
        // Keep completed evidence when the optional enrichment budget expires. Parent cancellation propagates.
        withTimeoutOrNull(budgetMillis) {
            gate.withLock {
                coroutineScope {
                    candidates.map { number -> async {
                        permits.withPermit {
                            val key = id to number
                            val cached = synchronized(cache) { cache[key]?.takeIf {
                                (clock() - it.at).coerceAtLeast(0) < TimeUnit.MINUTES.toMillis(5)
                            }?.audio }
                            val audio = cached ?: try {
                                fetch(id, number)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) { null }
                            if (audio != null) {
                                result[number] = audio
                                if (cached == null) synchronized(cache) {
                                    cache[key] = Cached(clock(), audio)
                                    if (cache.size > 256) cache.remove(cache.keys.first())
                                }
                            }
                        }
                    } }.awaitAll()
                }
            }
        }
        return result.toMap()
    }
}

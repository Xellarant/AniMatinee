// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.util.ArrayDeque
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Finite, single-worker verification; the home request only reads cache and enqueues work. */
internal class AniWaveDubShelfVerifier(
    parent: CoroutineScope,
    private val verify: suspend (AniWaveCxCard) -> Boolean,
    private val clock: () -> Long = ::aniWaveElapsedMillis,
    private val budgetMillis: Long = 8_000,
) {
    private data class Result(val verified: Boolean, val until: Long)
    private class Work(val card: AniWaveCxCard)
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val lock = Any()
    private val cache = LinkedHashMap<Int, Result>()
    private val queue = ArrayDeque<Work>()
    private val pending = mutableMapOf<Int, Work>()
    private var running = false
    private var blockedUntil = 0L

    fun offer(card: AniWaveCxCard): Boolean = synchronized(lock) {
        val now = clock()
        if (!scope.isActive) return@synchronized false
        cache[card.id]?.takeIf { it.until > now }?.let { return@synchronized it.verified }
        cache.remove(card.id)
        if (!scope.isActive || now < blockedUntil || card.id in pending || pending.size >= 12 || queue.size >= 12) {
            return@synchronized false
        }
        val work = Work(card)
        pending[card.id] = work
        queue.addLast(work)
        startLocked()
        false
    }

    private fun startLocked() {
        if (running || queue.isEmpty() || !scope.isActive) return
        running = true
        scope.launch { drain() }
    }

    // A newer publisher zero count must also invalidate any older/in-flight positive evidence.
    fun forget(id: Int) { record(id, false) }
    fun confirm(id: Int) { record(id, true) }

    private fun record(id: Int, verified: Boolean) {
        synchronized(lock) {
            cache[id] = Result(verified, aniWaveDeadline(clock(), 300))
            if (cache.size > 256) cache.remove(cache.keys.first())
            pending.remove(id)
        }
    }

    private suspend fun drain() {
        try {
            while (scope.isActive) {
                val work = synchronized(lock) {
                    if (queue.isEmpty()) null else queue.removeFirst()
                } ?: return
                if (synchronized(lock) { pending[work.card.id] !== work }) continue
                val confirmed = try {
                    withTimeoutOrNull(budgetMillis) { verify(work.card) } == true
                } catch (cancelled: CancellationException) {
                    synchronized(lock) { if (pending[work.card.id] === work) pending.remove(work.card.id) }
                    throw cancelled
                } catch (error: AniWaveRequestException) {
                    if (error.failures.any { it.status == 403 || it.status == 429 || it.hint == AniWaveResponseHint.VERIFICATION }) {
                        synchronized(lock) {
                            val retry = error.failures.mapNotNull { it.retrySeconds }.maxOrNull() ?: 60
                            blockedUntil = aniWaveDeadline(clock(), retry.coerceAtLeast(60))
                            queue.clear()
                            pending.clear()
                        }
                    }
                    false
                } catch (_: Exception) { false }
                synchronized(lock) {
                    if (pending[work.card.id] === work) {
                        pending.remove(work.card.id)
                        cache[work.card.id] = Result(confirmed, aniWaveDeadline(clock(), if (confirmed) 300 else 60))
                        if (cache.size > 256) cache.remove(cache.keys.first())
                    }
                }
            }
        } finally {
            synchronized(lock) { running = false; startLocked() }
        }
    }

    fun close() {
        scope.cancel()
        synchronized(lock) { pending.clear(); queue.clear(); cache.clear() }
    }
}

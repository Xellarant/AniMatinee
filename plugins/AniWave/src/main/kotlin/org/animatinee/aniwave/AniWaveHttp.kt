// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response

internal const val ANIWAVE_BROWSER_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

private val metadataClockStart = System.nanoTime()
internal fun aniWaveElapsedMillis(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - metadataClockStart)

// Keep .cx bookmark identities stable, but send guest requests to the working .bz origin.
// Only retry transport failures. Both hosts require normal certificate and hostname checks.
internal suspend fun <T> withAniWaveMirror(url: String, request: suspend (String) -> T): T {
    val original = url.toHttpUrlOrNull()
    if (original == null || !original.isHttps || original.host != "aniwave.cx" || original.port != 443 ||
        original.username.isNotEmpty() || original.password.isNotEmpty()
    ) return request(url)

    val preferred = original.newBuilder().host("aniwave.bz").build()
    return try {
        request(preferred.toString())
    } catch (error: AniWaveRequestException) {
        if (error.failure.host != preferred.host || error.failure.problem !in setOf(
                AniWaveProblem.DNS, AniWaveProblem.CONNECTION, AniWaveProblem.TIMEOUT,
            )
        ) throw error
        request(url)
    }
}

// Match the site's public AniList client: a rate-limited/unavailable proxy can use
// the upstream GraphQL service directly. Do not retry upstream failures recursively.
internal suspend fun <T> withAniListFallback(url: String, request: suspend (String) -> T): T = try {
    request(url)
} catch (error: AniWaveRequestException) {
    val original = url.toHttpUrlOrNull()
    val retryable = error.failure.problem in setOf(AniWaveProblem.DNS, AniWaveProblem.CONNECTION, AniWaveProblem.TIMEOUT) ||
        (error.failure.problem == AniWaveProblem.HTTP && error.failure.status?.let { it == 429 || it in 500..599 } == true)
    if (original == null || !original.isHttps || original.port != 443 ||
        original.host !in setOf("aniwave.cx", "aniwave.bz") || original.encodedPath != "/api/anilist" ||
        original.username.isNotEmpty() || original.password.isNotEmpty() || original.query != null ||
        error.failure.host !in setOf("aniwave.cx", "aniwave.bz") || !retryable
    ) throw error
    try {
        request("https://graphql.anilist.co")
    } catch (upstream: AniWaveRequestException) {
        throw AniWaveRequestException(upstream.failure, error.failures + upstream.previousFailures)
    }
}

/** Shared only by public AniList JSON requests; playback transport is unaffected. */
internal class AniListRequestPolicy(
    private val clock: () -> Long = ::aniWaveElapsedMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val spacingMillis: Long = 2_000,
) {
    private data class Blocked(val until: Long, val failure: AniWaveFailure)
    private val lock = Mutex()
    private val blocked = mutableMapOf<String, Blocked>()
    private val next = mutableMapOf<String, Long>()

    suspend fun <T> request(url: String, fetch: suspend (String) -> T): T = withAniListFallback(url) { endpoint ->
        val parsed = endpoint.toHttpUrlOrNull()
        val key = parsed?.takeIf {
            it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() && it.query == null &&
                ((it.host in setOf("aniwave.cx", "aniwave.bz") && it.encodedPath == "/api/anilist") ||
                    (it.host == "graphql.anilist.co" && it.encodedPath == "/"))
        }?.host
        if (key == null) fetch(endpoint) else lock.withLock {
            blocked[key]?.takeIf { it.until > clock() }?.let {
                val remaining = (it.until - clock()).coerceAtLeast(0)
                throw AniWaveRequestException(it.failure.retryIn(remaining / 1000 + if (remaining % 1000 > 0) 1 else 0))
            }
            blocked.remove(key)
            val wait = (next.getOrDefault(key, 0) - clock()).coerceAtLeast(0)
            if (wait > 0) pause(wait)
            next[key] = aniWaveDeadline(clock(), (spacingMillis.coerceIn(0, 60_000) + 999) / 1000)
            try {
                fetch(endpoint)
            } catch (error: AniWaveRequestException) {
                if (error.failure.status?.let { it == 429 || it == 403 || it in 500..599 } == true) {
                    val seconds = (error.failure.retrySeconds ?: 60).coerceAtLeast(1)
                    val cooldown = Blocked(aniWaveDeadline(clock(), seconds), error.failure)
                    blocked[key] = cooldown
                    // The logical .cx endpoint and the responding .bz host share this cooldown.
                    if (key == "aniwave.cx" && error.failure.host == "aniwave.bz") blocked["aniwave.bz"] = cooldown
                }
                throw error
            }
        }
    }

}

internal fun aniWaveDeadline(now: Long, seconds: Long): Long =
    if (seconds > (Long.MAX_VALUE - now.coerceAtLeast(0)) / 1000) Long.MAX_VALUE else now + seconds * 1000

internal suspend fun <T> Call.readGuestBody(read: (Response) -> T): T = suspendCancellableCoroutine { waiting ->
    waiting.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = waiting.resumeWith(Result.failure(e))

        override fun onResponse(call: Call, response: Response) {
            val result = runCatching {
                response.use {
                    if (!waiting.isActive) return
                    read(it)
                }
            }
            waiting.resumeWith(result)
        }
    })
}

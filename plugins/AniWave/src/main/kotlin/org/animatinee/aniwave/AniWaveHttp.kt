// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.io.IOException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response

internal const val ANIWAVE_BROWSER_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

// Retry only the established catalog alias after a transport failure. HTTP responses,
// TLS verification failures and invalid content are not a reason to switch origins.
internal suspend fun <T> withAniWaveMirror(url: String, request: suspend (String) -> T): T = try {
    request(url)
} catch (error: AniWaveRequestException) {
    val original = url.toHttpUrlOrNull()
    if (original == null || !original.isHttps || original.host != "aniwave.cx" || original.port != 443 ||
        original.username.isNotEmpty() || original.password.isNotEmpty() ||
        error.failure.host != original.host || error.failure.problem !in setOf(
            AniWaveProblem.DNS, AniWaveProblem.CONNECTION, AniWaveProblem.TIMEOUT,
        )
    ) throw error
    request(original.newBuilder().host("aniwave.bz").build().toString())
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
    request("https://graphql.anilist.co")
}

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

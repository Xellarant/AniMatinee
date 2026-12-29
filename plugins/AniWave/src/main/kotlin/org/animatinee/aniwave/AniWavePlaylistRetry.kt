// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import java.io.InterruptedIOException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

private fun HttpUrl.isPlaylist() =
    isHttps && port == 443 && username.isEmpty() && password.isEmpty() && fragment == null &&
        encodedPath.endsWith(".m3u8", ignoreCase = true)

internal fun aniWavePlaylistInterceptor(link: ExtractorLink): Interceptor? {
    if (link.type != ExtractorLinkType.M3U8) return null
    val origin = link.headers["Origin"] ?: return null
    val host = origin.toHttpUrlOrNull()?.host ?: return null
    if (frameKind(host) != AniWaveFrameKind.STRM_CX || origin != "https://$host" || link.referer != "$origin/") return null
    val master = link.url.toHttpUrlOrNull()?.takeIf { it.isPlaylist() } ?: return null
    return AniWavePlaylistRetry(master)
}

// CloudStream installs this application interceptor per video source. Limit extra requests
// across player reloads and quality switches, including concurrent variant requests.
internal class AniWavePlaylistRetry(
    private val master: HttpUrl,
    private val pause: () -> Unit = { Thread.sleep(350) },
) : Interceptor {
    private var masterRetried = false
    private var variantRetried = false

    @Synchronized
    private fun reserveRetry(url: HttpUrl): Boolean {
        if (url == master) {
            if (masterRetried) return false
            masterRetried = true
        } else {
            if (variantRetried) return false
            variantRetried = true
        }
        return true
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        val response = chain.proceed(request)
        if (response.code != 502 && response.code != 504) return response
        if (request.method != "GET" || request.header("Range") != null ||
            url.host != master.host || !url.isPlaylist() ||
            response.priorResponse != null || response.cacheResponse != null || response.request.url != url ||
            response.header("Retry-After") != null || response.header("RateLimit-Reset") != null ||
            response.header("X-RateLimit-Reset") != null || response.header("cf-mitigated") != null ||
            chain.call().isCanceled() || Thread.currentThread().isInterrupted || !reserveRetry(url)
        ) return response

        // Release the first exchange before replaying the identical signed GET, once.
        response.close()
        try {
            pause()
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Playlist retry interrupted").apply { initCause(error) }
        }
        if (chain.call().isCanceled() || Thread.currentThread().isInterrupted) {
            throw InterruptedIOException("Playlist retry cancelled")
        }
        return chain.proceed(request)
    }
}

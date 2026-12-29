// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.extractorApis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Resolves the iframe servers advertised by an AniWaves.stream episode.
 *
 * The stream site deliberately exposes the selected iframe in the watch page.
 * We pass that exact URL to the installed CloudStream extractor for the host;
 * no guessed IDs or cross-catalog substitutions are made.
 */
internal class AniWaveStreamPlayback(
    private val apis: List<ExtractorApi> = extractorApis,
) {
    suspend fun resolve(
        episode: AniWaveStreamEpisode,
    ): AniWaveCxOptions {
        val streams = mutableListOf<AniWaveCxStream>()
        val subtitles = mutableListOf<AniWaveCxSubtitle>()
        val failures = mutableListOf<AniWaveFailure>()
        for (server in episode.servers) {
            val frame = server.url.toHttpUrlOrNull() ?: continue
            if (!frame.isHttps || frame.port != 443 || frame.username.isNotEmpty() ||
                frame.password.isNotEmpty() || frame.fragment != null
            ) continue
            val api = apis.lastOrNull { it.mainUrl.removeSuffix("/") == frame.origin() }
                ?: run {
                    failures += AniWaveFailure.at(AniWaveStage.FRAME, server.url, AniWaveProblem.NO_SOURCES)
                    continue
                }
            try {
                withTimeoutOrNull(12_000) {
                    api.getUrl(server.url, episode.url, { track ->
                        if (valid(track.url)) subtitles += AniWaveCxSubtitle(track.url, track.lang, track.headers.orEmpty())
                    }, { link ->
                        if (valid(link.url)) {
                            val type = if (link.type == ExtractorLinkType.M3U8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                            streams += AniWaveCxStream(
                                link.url,
                                server.label ?: frame.host,
                                link.quality.takeIf { it > 0 }?.let { "${it}p" } ?: "Auto",
                                link.headers,
                                link.referer.takeIf { it.isNotBlank() } ?: frame.origin(),
                                type == ExtractorLinkType.M3U8,
                            )
                        }
                    })
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failures += AniWaveFailure.at(AniWaveStage.FRAME, server.url, AniWaveProblem.INVALID)
            }
            if (streams.isNotEmpty()) break
        }
        return AniWaveCxOptions(
            streams.distinctBy { it.url },
            subtitles.distinctBy { it.url },
            failures.distinct(),
        )
    }

    private fun valid(value: String): Boolean = value.toHttpUrlOrNull()?.run {
        isHttps && port == 443 && username.isEmpty() && password.isEmpty() && fragment == null
    } == true

    private fun okhttp3.HttpUrl.origin(): String = "${scheme}://${host}"
}

// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.extractors.ByseSX
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.extractorApis
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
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
    private val byseAlias: (String) -> ExtractorApi = { origin ->
        ByseSX().apply { mainUrl = origin }
    },
) {
    suspend fun resolve(
        episode: AniWaveStreamEpisode,
    ): AniWaveCxOptions {
        val streams = mutableListOf<AniWaveCxStream>()
        val subtitles = mutableListOf<AniWaveCxSubtitle>()
        val failures = mutableListOf<AniWaveFailure>()
        for (server in episode.servers) {
            val frame = valid(server.url) ?: run {
                failures += AniWaveFailure.at(AniWaveStage.FRAME, server.url, AniWaveProblem.INVALID)
                continue
            }
            val api = apis.lastOrNull { normalizedOrigin(it.mainUrl) == frame.origin() }
                ?: if (server.label.equals("BYFMS", ignoreCase = true)) byseAlias(frame.origin()) else null
            if (api == null) {
                failures += AniWaveFailure.at(AniWaveStage.FRAME, server.url, AniWaveProblem.NO_SOURCES)
                continue
            }
            try {
                val before = streams.size
                val completed = withTimeoutOrNull(12_000) {
                    api.getUrl(frame.toString(), episode.url, { track ->
                        if (valid(track.url) != null) {
                            subtitles += AniWaveCxSubtitle(track.url, track.lang, track.headers.orEmpty())
                        }
                    }, { link ->
                        if (link.type == ExtractorLinkType.VIDEO || link.type == ExtractorLinkType.M3U8) {
                            if (valid(link.url) != null) {
                                streams += AniWaveCxStream(
                                    link.url,
                                    serverLabel(server, frame.host),
                                    link.quality.takeIf { it > 0 }?.let { "${it}p" } ?: "Auto",
                                    link.headers,
                                    valid(link.referer)?.toString() ?: frame.origin(),
                                    link.type == ExtractorLinkType.M3U8,
                                )
                            }
                        }
                    })
                }
                if (completed == null) {
                    failures += AniWaveFailure.at(AniWaveStage.FRAME, server.url, AniWaveProblem.TIMEOUT)
                } else if (streams.size == before) {
                    failures += AniWaveFailure.at(AniWaveStage.FRAME, server.url, AniWaveProblem.NO_SOURCES)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failures += AniWaveFailure.at(AniWaveStage.FRAME, server.url, extractorProblem(error))
            }
        }
        return AniWaveCxOptions(
            streams.distinctBy { it.url },
            subtitles.distinctBy { it.url },
            failures.distinct(),
        )
    }

    private fun valid(value: String): HttpUrl? = value.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
    }

    private fun normalizedOrigin(value: String): String? = valid(value)?.takeIf {
        it.encodedPath == "/" && it.encodedQuery == null
    }?.origin()

    private fun extractorProblem(error: Exception): AniWaveProblem = when (error) {
        is SSLException -> AniWaveProblem.TLS
        is UnknownHostException -> AniWaveProblem.DNS
        is InterruptedIOException -> AniWaveProblem.TIMEOUT
        is IOException -> AniWaveProblem.CONNECTION
        else -> AniWaveProblem.INVALID
    }

    private fun serverLabel(server: AniWaveStreamServer, host: String): String =
        listOfNotNull(
            server.label?.takeIf { it.isNotBlank() },
            when (server.dubbed) {
                true -> "English dub"
                false -> "Subbed"
                null -> null
            },
        ).joinToString(" · ").ifBlank { host }

    private fun HttpUrl.origin(): String = "${scheme}://${host}"
}

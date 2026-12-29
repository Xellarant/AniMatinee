// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.extractorApis
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.net.URI
import org.jsoup.Jsoup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// CloudStream's generic dispatcher can fuzzy-match unrelated hosts. Only delegate
// the exact frame supplied by the player, with matching title, episode and edition.
internal class AniWaveRegisteredPlayer private constructor(
    private val frame: String, private val host: String, private val referer: String,
) {
    companion object {
        fun match(frame: String, origin: URI, id: Int, episode: Int, audio: String): AniWaveRegisteredPlayer? {
            if (audio !in setOf("sub", "dub") || id <= 0 || episode <= 0 ||
                origin.toString() !in setOf("https://aniwave.bz/", "https://aniwave.cx/")
            ) return null
            val mal = AniWaveArchive.entries.singleOrNull { it.id == id }?.malId
            val host = when {
                frame == "https://megaplay.buzz/stream/ani/$id/$episode/$audio" -> "megaplay.buzz"
                frame == "https://ani.pm/embed/ani/$id/$episode/$audio?autoplay=1" -> "ani.pm"
                mal != null && frame == "https://vidcloud.se/s-2/$mal/$episode/$audio?autostart=1" -> "vidcloud.se"
                else -> return null
            }
            return AniWaveRegisteredPlayer(frame, host, origin.toString())
        }
    }

    // Only match() can construct this object, so the catalog ID and audio are already checked.
    suspend fun directSources(
        fetch: suspend (String, String, Boolean) -> String = { url, ref, ajax ->
            getGuestPage(url, ref, AniWaveStage.FRAME, ajax)
        },
    ): AniWaveCxOptions? {
        val kind = frameKind(host) ?: return null
        val name = kind.label
        fun failed(problem: AniWaveProblem) = AniWaveCxOptions(failures = listOf(
            AniWaveFailure.at(AniWaveStage.FRAME, frame, problem)
        ))
        if (kind == AniWaveFrameKind.ANI_PM) return failed(AniWaveProblem.NO_SOURCES)
        val origin = "https://$host"
        return try {
            val body = fetch(frame, referer, false)
            val json = if (kind == AniWaveFrameKind.MEGA_PLAY) {
                val id = Jsoup.parse(body).select("#megaplay-player").singleOrNull()?.attr("data-id")
                    ?.takeIf { it.matches(Regex("[1-9][0-9]{0,17}")) } ?: return failed(AniWaveProblem.INVALID)
                val endpoint = "$origin/stream/getSources?id=$id&type=${frame.substringAfterLast('/')}"
                fetch(endpoint, frame, true)
            } else {
                // Sflix uses a player-specific ID. Never substitute the MAL ID or audio slug.
                // Accept only a direct source list supplied by this exact episode frame.
                if (!body.trimStart().startsWith("{")) return failed(AniWaveProblem.NO_SOURCES)
                body
            }
            val data = ObjectMapper().readTree(json) ?: return failed(AniWaveProblem.INVALID)
            val sources = data.path("sources")
            val entries = if (sources.isArray) sources.toList() else listOf(sources)
            val files = entries.map { it.path("file").asText("") }.filter {
                valid(it) && it.toHttpUrlOrNull()?.encodedPath?.endsWith(".m3u8", true) == true
            }.distinct()
            if (files.isEmpty()) {
                return failed(if (data.path("enc").asText("").isNotBlank() || data.path("encrypted").asBoolean())
                    AniWaveProblem.ENCRYPTED else AniWaveProblem.NO_SOURCES)
            }
            val headers = mapOf("User-Agent" to ANIWAVE_BROWSER_USER_AGENT, "Origin" to origin, "Referer" to "$origin/")
            val tracks = data.path("tracks").mapNotNull { track ->
                if (track.path("kind").asText() !in setOf("captions", "subtitles")) return@mapNotNull null
                val url = track.path("file").asText()
                val label = track.path("label").asText("")
                if (!valid(url) || label.isBlank()) return@mapNotNull null
                AniWaveCxSubtitle(url, label, headers)
            }.distinctBy { it.url }
            AniWaveCxOptions(files.map { AniWaveCxStream(it, name, "Auto", headers, "$origin/") }, tracks)
        } catch (error: AniWaveRequestException) {
            AniWaveCxOptions(failures = error.failures)
        } catch (_: IOException) {
            failed(AniWaveProblem.INVALID)
        }
    }

    private fun valid(value: String) = value.toHttpUrlOrNull()?.run {
        isHttps && port == 443 && username.isEmpty() && password.isEmpty() && fragment == null
    } == true

    suspend fun resolve(apis: List<ExtractorApi> = extractorApis): AniWaveCxOptions? {
        val api = apis.lastOrNull { it.mainUrl.removeSuffix("/") == "https://$host" } ?: return null
        val streams = mutableListOf<AniWaveCxStream>()
        val subtitles = mutableListOf<AniWaveCxSubtitle>()
        try {
            withTimeoutOrNull(8_000) {
                api.getUrl(frame, referer, { track ->
                    if (valid(track.url)) synchronized(subtitles) {
                        subtitles += AniWaveCxSubtitle(track.url, track.lang, track.headers.orEmpty())
                    }
                }, { link ->
                    if (link.type == ExtractorLinkType.M3U8 && valid(link.url) &&
                        (link.referer.isEmpty() || valid(link.referer)) && link.extractorData == null
                    ) synchronized(streams) {
                        val quality = if (link.quality > 0) "${link.quality}p" else "Auto"
                        streams += AniWaveCxStream(link.url, host, quality, link.headers, link.referer)
                    }
                })
            } ?: return null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        if (streams.isEmpty()) return null
        return AniWaveCxOptions(streams.distinctBy { it.url }, subtitles.distinctBy { it.url })
    }
}

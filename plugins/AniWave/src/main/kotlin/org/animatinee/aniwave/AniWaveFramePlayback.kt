// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

internal class AniWaveFramePlayback(private val get: suspend (String) -> String) {
    private val mapper = ObjectMapper()

    suspend fun resolve(value: String, mediaId: Int, episode: Int, audio: String, server: String): AniWaveCxOptions {
        fun invalid() = AniWaveCxOptions(failures = listOf(AniWaveFailure.at(AniWaveStage.FRAME, value, AniWaveProblem.INVALID)))
        if (!withoutCredentials(value)) return invalid()
        val url = value.toHttpUrlOrNull() ?: return invalid()
        if (!url.isHttps || url.host != "strm.cx" || url.port != 443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null ||
            url.encodedPath != "/stream/anilist/$mediaId/$episode/$audio"
        ) return invalid()
        return try {
            val html = aniWaveFetch(AniWaveStage.FRAME, value) { get(url.toString()) }
            val doc = Jsoup.parse(html, url.toString())
            val config = doc.select("script#strmcx-stream").singleOrNull()?.data() ?: return invalid()
            val data = mapper.readTree(config) ?: return invalid()
            if (data.path("src_type").asText() != "application/x-mpegurl" || !data.path("tracks").isArray) {
                return invalid()
            }
            val source = mediaUrl(data.path("src").asText()) ?: return invalid()
            val headers = mapOf(
                "User-Agent" to ANIWAVE_BROWSER_USER_AGENT,
                "Origin" to "https://strm.cx",
                "Referer" to "https://strm.cx/",
            )
            val tracks = data.path("tracks").mapNotNull { track ->
                if (track.path("kind").asText() !in setOf("subtitles", "captions")) return@mapNotNull null
                val file = mediaUrl(track.path("file").asText()) ?: return@mapNotNull null
                val label = track.path("label").asText().ifBlank { track.path("lang").asText() }
                    .takeIf { it.isNotBlank() } ?: return@mapNotNull null
                AniWaveCxSubtitle(file, label, headers)
            }.distinctBy { it.url }
            AniWaveCxOptions(listOf(AniWaveCxStream(source, server, "Auto",
                headers = headers, referer = "https://strm.cx/")), tracks)
        } catch (error: AniWaveRequestException) {
            AniWaveCxOptions(failures = listOf(error.failure))
        } catch (_: IOException) {
            invalid()
        }
    }

    private fun mediaUrl(value: String): String? = value.takeIf(::withoutCredentials)?.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
    }?.toString()

    private fun withoutCredentials(value: String): Boolean = try {
        val uri = URI(value)
        uri.rawUserInfo == null && uri.rawPath == value.toHttpUrlOrNull()?.encodedPath
    } catch (_: URISyntaxException) { false }
}

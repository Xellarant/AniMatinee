// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import java.net.URI
import java.net.URISyntaxException
import org.jsoup.Jsoup

internal data class AniWaveStream(val url: String, val height: Int?)

internal class AniWavePlayback(private val get: suspend (String) -> String) {
    private val mapper = ObjectMapper()

    suspend fun resolve(episodeUrl: String): List<AniWaveStream> {
        if (httpsUri(episodeUrl)?.host != "aniwave.si") return emptyList()
        val episode = Jsoup.parse(get(episodeUrl), episodeUrl)
        // Use the episode's selected player. Other hosts, download buttons and page ads
        // have independent playback flows and are not native media sources.
        val iframe = episode.selectFirst("#pembed iframe[src]")?.absUrl("src") ?: return emptyList()
        val player = httpsUri(iframe) ?: return emptyList()
        if (player.host != "www.blogger.com" || player.rawPath != "/video.g") return emptyList()

        // CDN URLs expire. Fetch the episode and its current player every time loadLinks runs.
        val document = Jsoup.parse(get(iframe))
        return document.select("c-wiz[data-p]").flatMap { formats(it.attr("data-p")) }
            .distinctBy { it.url }
    }

    private fun formats(payload: String): List<AniWaveStream> {
        // Blogger's data-p uses %.@. as the opening array delimiter. Field 7 of its
        // video record (outer field 7) contains the actual JSON player response.
        if (!payload.startsWith("%.@.")) return emptyList()
        val response = try {
            val fields = mapper.readTree("[" + payload.removePrefix("%.@."))
            val json = fields.path(7).path(7).textValue() ?: return emptyList()
            mapper.readTree(json) ?: return emptyList()
        } catch (_: JsonProcessingException) {
            return emptyList()
        }
        if (response.has("adPlacements") || response.has("playerAds") || response.has("adSlots")) {
            return emptyList()
        }
        val status = response.path("playabilityStatus").path("status").textValue()
        if (status != null && status != "OK") return emptyList()
        return response.path("streamingData").path("formats").mapNotNull { item ->
            val mime = item.path("mimeType").asText().substringBefore(';').trim()
            if (mime != "video/mp4" || item.path("audioChannels").asInt() < 1) return@mapNotNull null
            val url = item.path("url").textValue() ?: return@mapNotNull null
            val uri = httpsUri(url) ?: return@mapNotNull null
            if (uri.host?.endsWith(".googlevideo.com") != true || uri.rawPath != "/videoplayback") {
                return@mapNotNull null
            }
            AniWaveStream(url, item.path("height").asInt().takeIf { it > 0 })
        }
    }

    private fun httpsUri(value: String): URI? = try {
        URI(value).takeIf {
            it.scheme == "https" && it.host != null && it.rawUserInfo == null &&
                (it.port == -1 || it.port == 443) && it.rawFragment == null
        }
    } catch (_: URISyntaxException) {
        null
    }
}

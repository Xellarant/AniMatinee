// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

internal class AniWaveFramePlayback(
    private val get: suspend (String) -> String,
    private val fetch: suspend (String, String) -> String = { url, _ -> get(url) },
) {
    constructor(get: suspend (String) -> String) : this(get, { url, _ -> get(url) })

    private val mapper = ObjectMapper()

    suspend fun resolve(value: String, mediaId: Int, episode: Int, audio: String, server: String): AniWaveCxOptions {
        fun invalid() = AniWaveCxOptions(
            failures = listOf(AniWaveFailure.at(AniWaveStage.FRAME, value, AniWaveProblem.INVALID)),
        )
        if (!withoutCredentials(value)) return invalid()
        val url = value.toHttpUrlOrNull() ?: return invalid()
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() ||
            url.password.isNotEmpty() || url.fragment != null
        ) return invalid()
        val kind = frameKind(url.host) ?: return invalid()
        return try {
            when (kind) {
                AniWaveFrameKind.STRM_CX -> strmCx(value, url, mediaId, episode, audio, server)
                AniWaveFrameKind.MEGA_PLAY -> megaPlay(value, url, audio, server)
                AniWaveFrameKind.VID_CLOUD -> vidCloud(value, url, server)
                // ani.pm is intentionally extractor-only until its published response format
                // can be established from a trustworthy fixture.
                AniWaveFrameKind.ANI_PM -> invalid()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: AniWaveRequestException) {
            AniWaveCxOptions(failures = listOf(error.failure))
        } catch (_: IOException) {
            invalid()
        } catch (_: RuntimeException) {
            invalid()
        }
    }

    private suspend fun strmCx(
        value: String, url: HttpUrl, mediaId: Int, episode: Int, audio: String, server: String,
    ): AniWaveCxOptions {
        fun invalid() = AniWaveCxOptions(
            failures = listOf(AniWaveFailure.at(AniWaveStage.FRAME, value, AniWaveProblem.INVALID)),
        )
        if (url.encodedPath != "/stream/anilist/$mediaId/$episode/$audio") return invalid()
        val html = aniWaveFetch(AniWaveStage.FRAME, value) { get(url.toString()) }
        val doc = Jsoup.parse(html, url.toString())
        val config = doc.select("script#strmcx-stream").singleOrNull()?.data() ?: return invalid()
        val data = mapper.readTree(config) ?: return invalid()
        if (data.path("src_type").asText() != "application/x-mpegurl" || !data.path("tracks").isArray) {
            return invalid()
        }
        val headers = playerHeaders(url)
        val source = mediaUrl(data.path("src").asText()) ?: return invalid()
        val tracks = subtitles(data.path("tracks"), headers)
        return AniWaveCxOptions(
            listOf(AniWaveCxStream(source, server, "Auto", headers, "${url.origin()}/", true)),
            tracks,
        )
    }

    private suspend fun megaPlay(value: String, url: HttpUrl, audio: String, server: String): AniWaveCxOptions {
        val html = aniWaveFetch(AniWaveStage.FRAME, value) { get(url.toString()) }
        val doc = Jsoup.parse(html, url.toString())
        val id = doc.select("[data-id]").firstOrNull()?.attr("data-id").orEmpty()
            .ifBlank { Regex("""/stream/s-\d+/(\d+)/""").find(url.encodedPath)?.groupValues?.get(1).orEmpty() }
        if (id.isBlank()) return invalid(value)
        val type = Regex("""/stream/s-\d+/\d+/(dub|sub)(?:/|$)""", RegexOption.IGNORE_CASE)
            .find(url.encodedPath)?.groupValues?.get(1)?.lowercase() ?: audio
        val routes = megaRoutes(doc, url)
        for (route in routes) {
            val request = route.newBuilder().query(null)
                .addQueryParameter("id", id).addQueryParameter("id", id).addQueryParameter("type", type).build()
            val response = try {
                aniWaveFetch(AniWaveStage.FRAME, request.toString()) {
                    fetch(request.toString(), url.toString())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: AniWaveRequestException) {
                continue
            }
            val root = runCatching { mapper.readTree(response) }.getOrNull() ?: continue
            val file = plainFile(root) ?: decryptFile(root.path("enc").asText().takeIf(String::isNotBlank)) ?: continue
            return publish(file, root.path("tracks"), url, server)
        }
        return invalid(value)
    }

    private suspend fun vidCloud(value: String, url: HttpUrl, server: String): AniWaveCxOptions {
        val html = aniWaveFetch(AniWaveStage.FRAME, value) { get(url.toString()) }
        val doc = Jsoup.parse(html, url.toString())
        val id = doc.select("[id$='-player']").firstOrNull()?.attr("data-id").orEmpty()
        if (id.isBlank()) return invalid(value)
        val nonce = nonce(doc) ?: return invalid(value)
        val headers = playerHeaders(url)
        val paths = listOf("/embed-1/v3/e-1/getSources", "/embed-1/e-1/getSources")
        for (path in paths) {
            val request = url.newBuilder().encodedPath(path).query(null)
                .addQueryParameter("id", id).addQueryParameter("_k", nonce).build()
            val response = try {
                aniWaveFetch(AniWaveStage.FRAME, request.toString()) {
                    fetch(request.toString(), url.toString())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: AniWaveRequestException) {
                continue
            }
            val root = runCatching { mapper.readTree(response) }.getOrNull() ?: continue
            val file = plainFile(root) ?: continue
            return publish(file, root.path("tracks"), url, server)
        }
        return invalid(value)
    }

    private fun megaRoutes(doc: org.jsoup.nodes.Document, player: HttpUrl): List<HttpUrl> {
        val found = linkedSetOf<HttpUrl>()
        val routePattern = Regex("""(?i)(?:(https://[^"'\\s]+)?(/stream/getSources(?:New)?))""")
        var discovered = 0
        for (script in doc.select("script")) {
            val body = script.data()
            if (!body.contains("getSources") || !body.contains("AES-CBC")) continue
            for (match in routePattern.findAll(body)) {
                if (discovered++ >= 6) break
                val absolute = match.groupValues[1]
                val path = match.groupValues[2]
                val candidate = (absolute + path).toHttpUrlOrNull()
                    ?: player.newBuilder().encodedPath(path).query(null).build()
                if (candidate.isHttps && candidate.port == 443 &&
                    candidate.username.isEmpty() && candidate.password.isEmpty() && candidate.fragment == null
                ) found += candidate
            }
            if (discovered >= 6) break
        }
        val fallback = listOf("/stream/getSourcesNew", "/stream/getSources").map {
            player.newBuilder().encodedPath(it).query(null).build()
        }
        return (found + fallback).distinct().sortedByDescending { it.encodedPath.endsWith("New") }
    }

    private fun publish(file: String?, tracks: JsonNode, player: HttpUrl, server: String): AniWaveCxOptions {
        val media = file?.let(::mediaUrl) ?: return invalid(player.toString())
        val headers = playerHeaders(player)
        return AniWaveCxOptions(
            streams = listOf(AniWaveCxStream(
                media, server, "Auto", headers, player.origin(),
                media.toHttpUrlOrNull()?.encodedPath?.endsWith(".m3u8") == true,
            )),
            subtitles = subtitles(tracks, headers),
        )
    }

    private fun plainFile(root: JsonNode): String? =
        root.path("sources").path("file").textValue()?.takeIf(String::isNotBlank)
            ?: root.path("file").textValue()?.takeIf(String::isNotBlank)

    private fun decryptFile(encoded: String?): String? {
        if (encoded.isNullOrBlank()) return null
        return try {
            val ciphertext = Base64.getUrlDecoder().decode(encoded)
            if (ciphertext.isEmpty() || ciphertext.size % 16 != 0) return null
            val key = "i?LMTAx0Q6,:}50U".toByteArray(StandardCharsets.UTF_8).copyOf(32)
            val iv = "W0;27ToaUpl_P%'c".toByteArray(StandardCharsets.UTF_8).copyOf(16)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            plainFile(mapper.readTree(cipher.doFinal(ciphertext)))
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    private fun nonce(doc: org.jsoup.nodes.Document): String? {
        val text = doc.html()
        Regex("""[A-Za-z0-9]{48}""").find(text)?.value?.let { return it }
        val tokens = Regex("""[A-Za-z0-9]{16}""").findAll(text).map { it.value }.toList()
        return tokens.take(3).takeIf { it.size == 3 }?.joinToString("")
    }

    private fun subtitles(tracks: JsonNode, headers: Map<String, String>): List<AniWaveCxSubtitle> =
        tracks.takeIf { it.isArray }?.mapNotNull { track ->
            if (track.path("kind").asText() !in setOf("subtitles", "captions")) return@mapNotNull null
            val file = mediaUrl(track.path("file").asText()) ?: return@mapNotNull null
            val language = track.path("label").asText().ifBlank { track.path("lang").asText() }
                .takeIf(String::isNotBlank) ?: return@mapNotNull null
            AniWaveCxSubtitle(file, language, headers)
        }?.distinctBy { it.url }.orEmpty()

    private fun mediaUrl(value: String): String? = value.takeIf(::withoutCredentials)?.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
    }?.toString()

    private fun playerHeaders(player: HttpUrl): Map<String, String> = mapOf(
        "User-Agent" to ANIWAVE_BROWSER_USER_AGENT,
        "Origin" to player.origin(),
        "Referer" to "${player.origin()}/",
    )

    private fun invalid(value: String) = AniWaveCxOptions(
        failures = listOf(AniWaveFailure.at(AniWaveStage.FRAME, value, AniWaveProblem.INVALID)),
    )

    private fun withoutCredentials(value: String): Boolean = try {
        val uri = URI(value)
        uri.rawUserInfo == null && uri.rawPath == value.toHttpUrlOrNull()?.encodedPath
    } catch (_: URISyntaxException) {
        false
    }

    private fun HttpUrl.origin(): String = "${scheme}://${host}"
}

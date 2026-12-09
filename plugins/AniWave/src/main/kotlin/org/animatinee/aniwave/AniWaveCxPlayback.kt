/* SPDX-License-Identifier: GPL-3.0-or-later */
package org.animatinee.aniwave

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

internal data class AniWaveCxStream(val url: String, val server: String, val quality: String)
internal data class AniWaveCxSubtitle(val url: String, val language: String)
internal data class AniWaveCxOptions(
    val streams: List<AniWaveCxStream> = emptyList(),
    val subtitles: List<AniWaveCxSubtitle> = emptyList(),
)

internal class AniWaveCxPlayback(private val post: suspend (ByteArray) -> ByteArray = ::postGuestRequest) {
    private val requests = Semaphore(3)

    // A catalog check uses only the initial player reply. Playback resolves fresh links and mirrors.
    suspend fun hasDub(mediaId: Int, episode: Int, titleHint: String): Boolean {
        if (mediaId <= 0 || episode <= 0) return false
        val first = request(mediaId, episode, "dub", "", null, titleHint) ?: return false
        return first.nativeStreams(first.readyServers("dub")).isNotEmpty()
    }

    suspend fun resolve(
        mediaId: Int, episode: Int, dubbed: Boolean, titleHint: String, malId: Int? = null,
    ): AniWaveCxOptions {
        if (mediaId <= 0 || episode <= 0) return AniWaveCxOptions()
        val audio = if (dubbed) "dub" else "sub"

        // The site's initial play request leaves the server blank. Resolve only native HLS
        // alternatives the reply actually offers for this audio edition.
        suspend fun player(server: String) = request(mediaId, episode, audio, server, malId, titleHint)
        val first = player("") ?: return AniWaveCxOptions()
        val servers = first.readyServers(audio)
        val alternatives = servers.keys.filter { it != first.text(4) }.take(8)
        val replies = coroutineScope {
            listOf(first) + alternatives.map { code -> async { player(code) } }.awaitAll().filterNotNull()
        }
        val streams = mutableListOf<AniWaveCxStream>()
        val captions = linkedMapOf<String, Pair<String, String>>()
        for (reply in replies) {
            val links = reply.nativeStreams(servers)
            val label = links.firstOrNull()?.server ?: continue
            streams += links
            for (track in reply.messages(7)) {
                if (track.text(5) !in setOf(null, "", "captions", "subtitles")) continue
                val url = deliveryUrl(track.text(1)) ?: continue
                val language = track.text(2)?.takeIf(String::isNotBlank) ?: track.text(3)?.takeIf(String::isNotBlank)
                if (language != null && url !in captions) captions[url] = language to label
            }
        }
        // Different players can offer different translations under the same language label.
        // Keep the original track URLs and distinguish their menus without fetching captions at startup.
        val languageCounts = captions.values.groupingBy { it.first }.eachCount()
        val subtitles = captions.map { (url, track) ->
            val (language, server) = track
            val label = if (languageCounts[language] == 1) language else "$language ($server)"
            AniWaveCxSubtitle(url, label)
        }
        return AniWaveCxOptions(streams.distinctBy { it.url }, subtitles)
    }

    private suspend fun request(mediaId: Int, episode: Int, audio: String, server: String, malId: Int?, title: String): Fields? = try {
        val payload = encodeRequest(mediaId, episode, audio, server, malId, title)
        val response = requests.withPermit { post(payload) }
        Fields(response).takeIf { it.number(2) == episode.toLong() && it.text(3) == audio }
    } catch (_: IOException) {
        null
    }

    private fun Fields.readyServers(audio: String): Map<String, String> = messages(5).mapNotNull { entry ->
        val code = entry.text(1)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        val label = entry.text(2)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        if (entry.text(3) == audio && entry.number(4) == 1L && entry.text(5) == "hls") code to label else null
    }.toMap()

    private fun Fields.nativeStreams(servers: Map<String, String>): List<AniWaveCxStream> {
        if (number(1) != 1L || text(11) != "hls") return emptyList()
        val label = servers[text(4)] ?: return emptyList()
        return messages(6).mapNotNull { source ->
            if (source.number(3) != 1L || source.text(4) != "hls") return@mapNotNull null
            val url = deliveryUrl(source.text(1)) ?: return@mapNotNull null
            AniWaveCxStream(url, label, source.text(2)?.takeIf(String::isNotBlank) ?: "Auto")
        }
    }
}

private val site = URI("https://aniwave.cx/")
private const val MAX_REPLY = 256 * 1024
private val guestClient by lazy {
    OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
}

private fun deliveryUrl(value: String?): String? {
    if (value.isNullOrBlank()) return null
    return try {
        // The public player hands its same-origin URLs directly to JW Player. Preserve the
        // original path, query and delivery parameters for Media3 and subtitle requests.
        val uri = site.resolve(URI(value))
        uri.takeIf {
            it.scheme == "https" && it.host.equals(site.host, ignoreCase = true) && it.rawUserInfo == null &&
                (it.port == -1 || it.port == 443) && it.rawFragment == null && it.rawPath == "/api/m" && !it.rawQuery.isNullOrBlank()
        }?.toString()
    } catch (_: URISyntaxException) {
        null
    }
}

private suspend fun postGuestRequest(bytes: ByteArray): ByteArray = suspendCancellableCoroutine { waiting ->
    val type = "application/x-protobuf".toMediaType()
    val request = Request.Builder().url("https://aniwave.cx/api/p").post(bytes.toRequestBody(type)).build()
    val call = guestClient.newCall(request)
    waiting.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            waiting.resumeWith(Result.failure(IOException("Could not reach AniWave's guest player.")))
        }

        override fun onResponse(call: Call, response: Response) {
            val result = try {
                response.use {
                    if (!it.isSuccessful || it.body.contentType()?.let { mime -> mime.type == "application" && mime.subtype == "x-protobuf" } != true) {
                        throw IOException("AniWave did not return a player response.")
                    }
                    val source = it.body.source()
                    if (source.request(MAX_REPLY + 1L)) throw IOException("Oversized player response.")
                    Result.success(source.readByteArray())
                }
            } catch (_: IOException) {
                Result.failure(IOException("AniWave did not return a usable player response."))
            }
            waiting.resumeWith(result)
        }
    })
}

// Wire fields are defined by the site's public aniwave-player.js. Mirror its Proto3
// omission of the optional defaults, including the server on initial play.
private fun encodeRequest(mediaId: Int, episode: Int, audio: String, server: String, malId: Int?, title: String): ByteArray {
    val out = ByteArrayOutputStream()
    fun varint(value: Int) {
        var n = value
        while (n >= 128) {
            out.write((n and 127) or 128)
            n = n ushr 7
        }
        out.write(n)
    }
    fun number(field: Int, n: Int) {
        if (n <= 0) return
        varint(field shl 3)
        varint(n)
    }
    fun text(field: Int, value: String) {
        if (value.isEmpty()) return
        val data = value.toByteArray(Charsets.UTF_8)
        varint((field shl 3) or 2)
        varint(data.size)
        out.write(data)
    }
    number(1, mediaId)
    number(2, episode)
    text(3, audio)
    text(4, server)
    number(5, malId ?: 0)
    text(6, title)
    return out.toByteArray()
}

private class Fields(bytes: ByteArray) {
    private val numbers = mutableMapOf<Int, Long>()
    private val data = mutableMapOf<Int, MutableList<ByteArray>>()

    init {
        if (bytes.size > MAX_REPLY) throw IOException("Oversized player reply.")
        val input = DataInputStream(bytes.inputStream())
        while (input.available() > 0) {
            val key = input.varint()
            if (key !in 8L..0xffffffffL) throw IOException("Invalid player reply.")
            val field = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> numbers[field] = input.varint()
                1 -> input.readLong()
                2 -> {
                    val count = input.varint()
                    if (count !in 0L..input.available().toLong()) throw IOException("Incomplete player field.")
                    val value = ByteArray(count.toInt())
                    input.readFully(value)
                    data.getOrPut(field) { mutableListOf() }.add(value)
                }
                5 -> input.readInt()
                else -> throw IOException("Unexpected player field.")
            }
        }
    }

    fun number(field: Int): Long? = numbers[field]
    fun text(field: Int): String? = data[field]?.lastOrNull()?.toString(Charsets.UTF_8)
    fun messages(field: Int): List<Fields> = data[field].orEmpty().mapNotNull {
        try { Fields(it) } catch (_: IOException) { null }
    }
}

private fun DataInputStream.varint(): Long {
    var value = 0L
    for (shift in 0..63 step 7) {
        val b = readUnsignedByte()
        if (shift == 63 && b > 1) throw IOException("Invalid player field.")
        value = value or ((b and 127).toLong() shl shift)
        if ((b and 128) == 0) return value
    }
    throw IOException("Invalid player field.")
}

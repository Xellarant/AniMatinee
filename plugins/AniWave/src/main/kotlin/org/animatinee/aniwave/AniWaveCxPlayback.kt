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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal data class AniWaveCxStream(
    val url: String, val server: String, val quality: String,
    val headers: Map<String, String> = emptyMap(), val referer: String = "", val hls: Boolean = true,
)
internal data class AniWaveCxSubtitle(
    val url: String, val language: String, val headers: Map<String, String> = emptyMap(),
)
internal data class AniWaveCxOptions(
    val streams: List<AniWaveCxStream> = emptyList(),
    val subtitles: List<AniWaveCxSubtitle> = emptyList(),
    val failures: List<AniWaveFailure> = emptyList(),
)

/** Per-episode flags are independent of the API's generic ready-server labels. */
internal data class AniWaveCxAudio(val sub: Boolean?, val hardsub: Boolean?, val dub: Boolean?) {
    fun permits(dubbed: Boolean): Boolean? = if (dubbed) dub else sub
}

@Suppress("UNUSED_PARAMETER") // Keep the provider's title/MAL hint callback signature compatible.
internal class AniWaveCxPlayback internal constructor(
    getFrame: suspend (String) -> String,
    fetchFrame: suspend (String, String) -> String,
    private val transport: AniWavePlayerTransport,
) {
    constructor() : this(::getGuestFrame, ::getGuestFrameAt, AniWavePlayerTransport(::postGuestRequest))

    constructor(
        getFrame: suspend (String) -> String = ::getGuestFrame,
        origin: URI = site,
        post: suspend (ByteArray) -> ByteArray,
    ) : this(getFrame, { url, _ -> getFrame(url) }, AniWavePlayerTransport { AniWavePlayerResponse(post(it), origin) })

    constructor(
        getFrame: suspend (String) -> String = ::getGuestFrame,
        origin: URI = site,
        post: suspend (ByteArray) -> ByteArray,
        fetchFrame: suspend (String, String) -> String,
    ) : this(getFrame, fetchFrame, AniWavePlayerTransport { AniWavePlayerResponse(post(it), origin) })

    private val requests = Semaphore(3)
    private val frames = AniWaveFramePlayback(getFrame, fetchFrame)

    // One normal pre-resolve, without fetching player frames or media. Missing flags stay unknown.
    suspend fun audioAvailability(mediaId: Int, episode: Int): AniWaveCxAudio? {
        if (mediaId <= 0 || episode <= 0) return null
        return request(mediaId, episode, "sub", "").fields?.audio()
            ?.takeIf { it.sub != null || it.hardsub != null || it.dub != null }
    }

    // A catalog check uses only the initial player reply. Playback resolves fresh links and mirrors.
    suspend fun hasDub(mediaId: Int, episode: Int, titleHint: String): Boolean {
        if (mediaId <= 0 || episode <= 0) return false
        val first = request(mediaId, episode, "dub", "").fields ?: return false
        if (first.audio().dub == false) return false
        return options(first, first.readyServers("dub"), mediaId, episode, "dub").streams.isNotEmpty()
    }

    suspend fun resolve(
        mediaId: Int, episode: Int, dubbed: Boolean, titleHint: String, malId: Int? = null,
    ): AniWaveCxOptions {
        if (mediaId <= 0 || episode <= 0) return AniWaveCxOptions()
        val audio = if (dubbed) "dub" else "sub"

        // The site's initial play request leaves the server blank. Resolve only native HLS
        // alternatives the reply actually offers for this audio edition.
        suspend fun player(server: String) = request(mediaId, episode, audio, server)
        val initial = player("")
        val first = initial.fields ?: return AniWaveCxOptions(failures = listOfNotNull(initial.failure))
        if (first.audio().permits(dubbed) == false) return AniWaveCxOptions(failures = listOf(audioFailure(dubbed, first.origin)))
        val servers = first.readyServers(audio)
        val alternatives = servers.keys.filter { it != first.text(4) }.take(8)
        val replies = coroutineScope {
            listOf(initial) + alternatives.map { code -> async { player(code) } }.awaitAll()
        }
        val alternativesByUrl = linkedMapOf<String, AniWaveRegisteredPlayer>()
        val streams = mutableListOf<AniWaveCxStream>()
        val failures = mutableListOf<AniWaveFailure>()
        val captions = linkedMapOf<String, Pair<AniWaveCxSubtitle, String>>()
        for (result in replies) {
            result.failure?.let(failures::add)
            val reply = result.fields ?: continue
            val resolved = options(reply, servers, mediaId, episode, audio) { frame, player ->
                alternativesByUrl[frame] = player
            }
            failures += resolved.failures
            val links = resolved.streams
            val label = links.firstOrNull()?.server ?: continue
            streams += links
            for (track in resolved.subtitles) captions.getOrPut(track.url) { track to label }
            for (track in reply.messages(7)) {
                if (track.text(5) !in setOf(null, "", "captions", "subtitles")) continue
                val url = deliveryUrl(track.text(1), reply.origin) ?: continue
                val language = track.text(2)?.takeIf(String::isNotBlank) ?: track.text(3)?.takeIf(String::isNotBlank)
                if (language != null && url !in captions) captions[url] = AniWaveCxSubtitle(url, language) to label
            }
        }
        if (streams.isEmpty()) {
            for (player in alternativesByUrl.values) player.resolve()?.let { return it }
            for (player in alternativesByUrl.values) {
                val result = player.directSources() ?: continue
                if (result.streams.isNotEmpty()) return result
                failures.addAll(0, result.failures)
            }
        }
        // Different players can offer different translations under the same language label.
        // Keep the original track URLs and distinguish their menus without fetching captions at startup.
        val languageCounts = captions.values.groupingBy { it.first.language }.eachCount()
        val subtitles = captions.values.map { (track, server) ->
            val label = if (languageCounts[track.language] == 1) track.language else "${track.language} ($server)"
            track.copy(language = label)
        }
        return AniWaveCxOptions(streams.distinctBy { it.url }, subtitles, failures.distinct())
    }

    private data class PlayerReply(val fields: Fields? = null, val failure: AniWaveFailure? = null)

    private fun failure(problem: AniWaveProblem, origin: URI = site) = AniWaveFailure.at(AniWaveStage.PLAYER, origin.toString(), problem)
    private fun audioFailure(dubbed: Boolean, origin: URI) = failure(
        if (dubbed) AniWaveProblem.NO_DUB else AniWaveProblem.NO_SUB, origin)

    private fun Fields.audio() = AniWaveCxAudio(flag(12), flag(13), flag(14))
    private fun Fields.flag(field: Int): Boolean? = when (number(field)) { 0L -> false; 1L -> true; else -> null }

    private suspend fun request(mediaId: Int, episode: Int, audio: String, server: String): PlayerReply = try {
        val payload = encodeRequest(mediaId, episode, audio, server)
        val response = requests.withPermit { aniWaveFetch(AniWaveStage.PLAYER, site.toString()) { transport.post(payload) } }
        val fields = try { Fields(response.bytes, response.origin) } catch (_: IOException) {
            throw AniWaveRequestException(failure(AniWaveProblem.INVALID, response.origin))
        }
        if (fields.number(1) == 0L) PlayerReply(failure = failure(AniWaveProblem.UNAVAILABLE, fields.origin))
        else if (fields.number(1) != 1L) PlayerReply(failure = failure(AniWaveProblem.INVALID, fields.origin))
        else if (fields.number(2) == episode.toLong() && fields.text(3) == audio) PlayerReply(fields)
        else PlayerReply(failure = failure(AniWaveProblem.MISMATCH, fields.origin))
    } catch (error: AniWaveRequestException) {
        PlayerReply(failure = error.failure)
    } catch (_: IOException) {
        PlayerReply(failure = failure(AniWaveProblem.INVALID))
    }

    private fun Fields.readyServers(audio: String): Map<String, String> = messages(5).mapNotNull { entry ->
        val code = entry.text(1)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        val label = entry.text(2)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        if (entry.text(3) == audio && entry.number(4) == 1L && entry.text(5) in setOf("hls", "frame")) code to label else null
    }.toMap()

    private suspend fun options(
        reply: Fields, servers: Map<String, String>, id: Int, episode: Int, audio: String,
        rememberFrame: (String, AniWaveRegisteredPlayer) -> Unit = { _, _ -> },
    ): AniWaveCxOptions {
        if (reply.number(1) != 1L) return AniWaveCxOptions(failures = listOf(failure(AniWaveProblem.UNAVAILABLE, reply.origin)))
        if (reply.audio().permits(audio == "dub") == false) return AniWaveCxOptions(
            failures = listOf(audioFailure(audio == "dub", reply.origin)))
        val native = reply.nativeStreams(servers)
        if (reply.text(11) != "frame") return AniWaveCxOptions(native,
            failures = if (native.isEmpty()) listOf(failure(AniWaveProblem.NO_SOURCES, reply.origin)) else emptyList())
        val label = servers[reply.text(4)] ?: return AniWaveCxOptions(failures = listOf(failure(AniWaveProblem.NO_SOURCES, reply.origin)))
        val sources = mutableListOf<AniWaveCxStream>()
        val tracks = mutableListOf<AniWaveCxSubtitle>()
        val failures = mutableListOf<AniWaveFailure>()
        for (source in reply.messages(6)) {
            if (source.text(4) != "frame") continue
            val frame = source.text(1) ?: continue
            val player = AniWaveRegisteredPlayer.match(frame, reply.origin, id, episode, audio)
            if (player != null) {
                rememberFrame(frame, player)
                continue
            }
            val result = frames.resolve(frame, id, episode, audio, label)
            sources += result.streams
            tracks += result.subtitles
            failures += result.failures
        }
        if (sources.isEmpty() && failures.isEmpty()) failures += failure(AniWaveProblem.NO_SOURCES, reply.origin)
        return AniWaveCxOptions(sources, tracks, failures)
    }

    private fun Fields.nativeStreams(servers: Map<String, String>): List<AniWaveCxStream> {
        if (number(1) != 1L || text(11) != "hls") return emptyList()
        val label = servers[text(4)] ?: return emptyList()
        return messages(6).mapNotNull { source ->
            if (source.number(3) != 1L || source.text(4) != "hls") return@mapNotNull null
            val url = deliveryUrl(source.text(1), origin) ?: return@mapNotNull null
            AniWaveCxStream(url, label, source.text(2)?.takeIf(String::isNotBlank) ?: "Auto")
        }
    }
}

private val site = URI("https://aniwave.cx/")
internal data class AniWavePlayerResponse(val bytes: ByteArray, val origin: URI)
internal fun interface AniWavePlayerTransport {
    suspend fun post(bytes: ByteArray): AniWavePlayerResponse
}
private const val MAX_REPLY = 256 * 1024
private val guestClient by lazy {
    val cookies = object : CookieJar {
        private val saved = mutableListOf<Cookie>()
        @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            for (cookie in cookies) {
                saved.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
                saved.add(cookie)
            }
            saved.removeAll { it.expiresAt <= System.currentTimeMillis() }
        }
        @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> =
            saved.filter { it.expiresAt > System.currentTimeMillis() && it.matches(url) }
    }
    OkHttpClient.Builder().cookieJar(cookies).callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
}

private fun deliveryUrl(value: String?, origin: URI): String? {
    if (value.isNullOrBlank()) return null
    return try {
        // The public player hands its same-origin URLs directly to JW Player. Preserve the
        // original path, query and delivery parameters for Media3 and subtitle requests.
        val uri = origin.resolve(URI(value))
        uri.takeIf {
            it.scheme == "https" && it.host.equals(origin.host, ignoreCase = true) && it.rawUserInfo == null &&
                (it.port == -1 || it.port == 443) && it.rawFragment == null && it.rawPath == "/api/m" && !it.rawQuery.isNullOrBlank()
        }?.toString()
    } catch (_: URISyntaxException) {
        null
    }
}

private suspend fun postGuestRequest(bytes: ByteArray): AniWavePlayerResponse = withAniWaveMirror("https://aniwave.cx/api/p") { endpoint ->
    postGuestRequestAt(bytes, endpoint)
}

private suspend fun postGuestRequestAt(bytes: ByteArray, endpoint: String): AniWavePlayerResponse = aniWaveFetch(AniWaveStage.PLAYER, endpoint) {
    val initial = URI(endpoint).resolve("/")
    val fields = Fields(bytes)
    val id = fields.number(1) ?: throw IOException("Missing media ID.")
    val episode = fields.number(2) ?: throw IOException("Missing episode number.")
    val path = "watch/$id/ep-$episode"
    val origin = guestPage(initial.resolve(path).toString(), initial.toString(), AniWaveStage.WATCH).origin
    val watch = origin.resolve(path).toString()
    val player = origin.resolve("api/p").toString()
    val type = "application/x-protobuf".toMediaType()
    val request = Request.Builder().url(player).post(bytes.toRequestBody(type))
        .header("User-Agent", ANIWAVE_BROWSER_USER_AGENT).header("Origin", origin.toString().removeSuffix("/"))
        .header("Referer", watch).header("Accept", "application/x-protobuf").build()
    guestClient.newCall(request).readGuestBody { response ->
        response.requireAniWaveSuccess(AniWaveStage.PLAYER)
        val mime = response.body.contentType()
        if (mime?.type != "application" || mime.subtype != "x-protobuf") {
            throw AniWaveRequestException(AniWaveFailure.at(AniWaveStage.PLAYER, request.url.toString(), AniWaveProblem.INVALID, response.code))
        }
        val source = response.body.source()
        if (source.request(MAX_REPLY + 1L)) throw AniWaveRequestException(AniWaveFailure.at(AniWaveStage.PLAYER, request.url.toString(), AniWaveProblem.INVALID, response.code))
        AniWavePlayerResponse(source.readByteArray(), origin)
    }
}

private suspend fun getGuestFrame(url: String): String = getGuestPage(url, "https://aniwave.cx/", AniWaveStage.FRAME)

private suspend fun getGuestFrameAt(url: String, referer: String): String =
    getGuestPage(url, referer, AniWaveStage.FRAME)

internal suspend fun getGuestPage(url: String, referer: String, stage: AniWaveStage, ajax: Boolean = false): String =
    guestPage(url, referer, stage, ajax).body

private data class GuestPage(val origin: URI, val body: String)

// Only the first numeric watch URL may move to the canonical site. Never forward a POST.
internal fun canonicalWatchRedirect(stage: AniWaveStage, url: String, location: String): Boolean =
    stage == AniWaveStage.WATCH &&
        Regex("""https://aniwave\.bz/watch/[0-9]+/ep-[0-9]+""").matches(url) &&
        location == url.replaceFirst("https://aniwave.bz/", "https://aniwave.cx/")

private suspend fun guestPage(url: String, referer: String, stage: AniWaveStage, ajax: Boolean = false): GuestPage = aniWaveFetch(stage, url) {
    fun invalid(): Nothing = throw AniWaveRequestException(AniWaveFailure.at(stage, url, AniWaveProblem.INVALID))
    var origin = URI(url).resolve("/")
    var current = url
    repeat(4) { hop ->
        val request = Request.Builder().url(current).header("User-Agent", ANIWAVE_BROWSER_USER_AGENT)
            .header("Referer", if (stage == AniWaveStage.WATCH) origin.toString() else referer)
            .apply { if (ajax) header("X-Requested-With", "XMLHttpRequest") }.build()
        val result = guestClient.newCall(request).readGuestBody { response ->
            if (response.code in setOf(301, 302, 303, 307, 308)) {
                (response.header("Location") ?: invalid()) to null
            } else {
                response.requireAniWaveSuccess(stage)
                if (response.body.source().request(512 * 1024 + 1L)) invalid()
                null to response.body.string()
            }
        }
        result.second?.let { return@aniWaveFetch GuestPage(origin, it) }
        if (hop == 0 && canonicalWatchRedirect(stage, url, checkNotNull(result.first))) {
            origin = site
            current = site.resolve(URI(url).rawPath).toString()
            return@repeat
        }
        val next = try { URI(current).resolve(URI(result.first)) } catch (_: URISyntaxException) {
            invalid()
        }
        if (next.scheme != "https" || next.host != origin.host || next.rawUserInfo != null ||
            next.rawFragment != null || (next.port != -1 && next.port != 443)
        ) invalid()
        current = next.toString()
    }
    invalid()
}

// Wire fields are defined by the site's public aniwave-player.js. Mirror its Proto3
// omission of the optional defaults, including the server on initial play.
private fun encodeRequest(mediaId: Int, episode: Int, audio: String, server: String): ByteArray {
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
    return out.toByteArray()
}

private class Fields(bytes: ByteArray, val origin: URI = site) {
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
        try { Fields(it, origin) } catch (_: IOException) { null }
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

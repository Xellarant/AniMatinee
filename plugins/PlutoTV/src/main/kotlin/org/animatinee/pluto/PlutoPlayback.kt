/* SPDX-License-Identifier: GPL-3.0-or-later
 * Pluto stitched HLS and guest-bearer usage adapted from Bnyro/GermanProviders,
 * PlutoTV.kt, revision 2589f45f9cace1e01ac53d82a825a1a8d400b070.
 */
package org.animatinee.pluto

import com.lagradost.cloudstream3.ErrorLoadingException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val STREAM = "#EXT-X-STREAM-INF:"
private const val MEDIA = "#EXT-X-MEDIA:"
private const val IFRAME = "#EXT-X-I-FRAME-STREAM-INF:"
private const val KEY = "#EXT-X-KEY:"
private const val SESSION_KEY = "#EXT-X-SESSION-KEY:"
private const val MAX_PLAYLIST_BYTES = 2L * 1024 * 1024
private val attribute = Regex("""(?:^|,)([A-Z0-9-]+)=("[^"]*"|[^,"]+)""")
private val uriScheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
private val resourceSuffixes = setOf("ts", "m4s", "mp4", "aac", "mp3", "vtt", "key", "bin")

private fun attributes(line: String): Map<String, String> =
    attribute.findAll(line.substringAfter(':')).associate {
        it.groupValues[1] to it.groupValues[2].removeSurrounding("\"")
    }

private fun supportedKeys(lines: List<String>): Boolean = lines.all { line ->
    if (line == "#EXT-X-KEY" || line == "#EXT-X-SESSION-KEY") return@all false
    if (!line.startsWith(KEY) && !line.startsWith(SESSION_KEY)) return@all true
    val fields = attributes(line)
    when (fields["METHOD"]) {
        "NONE" -> line.startsWith(KEY) && fields.size == 1
        // Media3's HLS data source reads identity AES keys during normal playback.
        // SAMPLE-AES, non-identity key formats and unknown methods are unsupported.
        "AES-128" -> {
            val uri = fields["URI"].orEmpty()
            uri.isNotBlank() && (!uriScheme.containsMatchIn(uri) || uri.startsWith("https://", true)) &&
                (fields["KEYFORMAT"] ?: "identity") == "identity" &&
                "1" in (fields["KEYFORMATVERSIONS"] ?: "1").split('/')
        }
        else -> false
    }
}

private fun String.playlistLines(): List<String> = trim().lineSequence().map(String::trim).toList()

internal fun compatibleHlsMedia(text: String): Boolean {
    val lines = text.playlistLines()
    return lines.firstOrNull() == "#EXTM3U" && lines.any { it.startsWith("#EXTINF:") } &&
        lines.none { it.startsWith(STREAM) } &&
        lines.any { it.isNotEmpty() && !it.startsWith('#') } && supportedKeys(lines)
}

private fun HttpUrl.isWebAddress(): Boolean =
    isHttps && username.isEmpty() && password.isEmpty() && fragment == null

internal fun needsPlutoAuthorization(master: HttpUrl, request: HttpUrl): Boolean =
    master.isWebAddress() && request.isWebAddress() &&
        (master.host == "pluto.tv" || master.host.endsWith(".pluto.tv")) &&
        request.host == master.host && request.port == master.port &&
        request.encodedPath.substringAfterLast('.').lowercase() !in resourceSuffixes &&
        (request == master || request.encodedPath.endsWith(".m3u8", ignoreCase = true))

private data class Playlist(val url: HttpUrl, val text: String)
private sealed class PlaylistReply {
    class Moved(val location: String) : PlaylistReply()
    class Read(val text: String) : PlaylistReply()
}
private class PlaybackSession(val credentials: PlutoPlayback, val first: Playlist, val children: Set<HttpUrl>)

internal class PlutoHls(client: OkHttpClient = OkHttpClient()) {
    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
    private val sessions = LinkedHashMap<String, PlaybackSession>()
    private val probeSlots = Semaphore(4)

    suspend fun resolve(playback: PlutoPlayback): String {
        val session = try {
            withTimeoutOrNull(25_000L) { prepare(playback) }
                ?: throw ErrorLoadingException("Pluto TV timed out while loading this title.")
        } catch (_: IOException) {
            // OkHttp exceptions may contain signed addresses. Keep them out of app logs.
            throw ErrorLoadingException("Pluto TV could not load a compatible HLS playlist for this title.")
        }
        // Media3 reads this handle through the provider interceptor. No playback
        // credential, signed CDN address or global HTTP header goes in ExtractorLink.
        val handle = "https://pluto.tv/.animatinee/${UUID.randomUUID()}.m3u8"
        synchronized(sessions) {
            if (sessions.size >= 16) sessions.remove(sessions.keys.first())
            sessions[handle] = session
        }
        return handle
    }

    fun interceptorFor(handle: String): Interceptor? {
        val session = synchronized(sessions) { sessions[handle] } ?: return null
        return Interceptor { chain ->
            val request = chain.request()
            val playlist = when {
                request.url.toString() == handle -> session.first
                request.url in session.children -> {
                    val child = runBlocking {
                        withTimeoutOrNull(15_000L) { fetch(session.credentials, request.url) }
                    } ?: throw IOException("Pluto TV media playlist timed out.")
                    if (!compatibleHlsMedia(child.text)) throw IOException("Unsupported Pluto TV media playlist.")
                    child
                }
                else -> {
                    // Segments, AES keys and captions are fetched by the integrated
                    // player using their original URLs. They receive no guest bearer.
                    if (!safeUrl(request.url, session.credentials)) throw IOException("Unsupported Pluto TV media address.")
                    return@Interceptor chain.proceed(request.newBuilder().removeHeader("Authorization").build())
                }
            }
            // Media3 resolves relative rendition/segment URIs against getUri(),
            // which OkHttpDataSource obtains from response.request.url.
            val finalRequest = request.newBuilder().url(playlist.url).removeHeader("Authorization").build()
            Response.Builder().request(finalRequest).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Content-Type", "application/vnd.apple.mpegurl")
                .body(playlist.text.toResponseBody("application/vnd.apple.mpegurl".toMediaType())).build()
        }
    }

    private suspend fun prepare(credentials: PlutoPlayback): PlaybackSession {
        if (!needsPlutoAuthorization(credentials.url, credentials.url)) throw IOException("Invalid Pluto TV HLS origin.")
        val root = fetch(credentials, credentials.url)
        val lines = root.text.playlistLines()
        if (lines.firstOrNull() != "#EXTM3U" || !supportedKeys(lines)) throw IOException("Unsupported HLS master.")
        if (compatibleHlsMedia(root.text)) return PlaybackSession(credentials, root, emptySet())

        // Verify only playlist references, never EXT-X-KEY, EXT-X-MAP or segment URIs.
        // Keep all compatible adaptive variants, their audio/subtitle groups, and ad markers.
        val renditionLines = mutableMapOf<Int, HttpUrl>()
        val uriLines = mutableSetOf<Int>()
        val groupLines = mutableMapOf<Pair<String?, String?>, MutableList<Int>>()
        val skipped = mutableSetOf<Int>()
        fun addRendition(index: Int, value: String) {
            val url = playlistUrl(root.url, value, credentials)
            if (url == null) skipped.add(index) else renditionLines[index] = url
        }
        for ((index, line) in lines.withIndex()) {
            when {
                line.startsWith(STREAM) -> {
                    val next = lines.getOrNull(index + 1) ?: throw IOException("Missing HLS variant.")
                    if (next.isEmpty() || next.startsWith('#')) throw IOException("Invalid HLS variant.")
                    addRendition(index, next)
                    uriLines.add(index + 1)
                }
                line.startsWith(MEDIA) || line.startsWith(IFRAME) -> {
                    val fields = attributes(line)
                    if (line.startsWith(MEDIA)) {
                        groupLines.getOrPut(fields["TYPE"] to fields["GROUP-ID"]) { mutableListOf() }.add(index)
                    }
                    fields["URI"]?.let { addRendition(index, it) }
                }
            }
        }
        val urls = renditionLines.values.toSet()
        if (urls.size > 48) throw IOException("Too many Pluto TV HLS renditions.")
        val compatible = coroutineScope {
            urls.map { url ->
                async {
                    probeSlots.withPermit {
                        try { url.takeIf { compatibleHlsMedia(fetch(credentials, url).text) } }
                        catch (_: IOException) { null }
                    }
                }
            }.awaitAll().filterNotNull().toSet()
        }
        skipped.addAll(renditionLines.filterValues { it !in compatible }.keys)
        val replacements = mutableMapOf<Int, String>()
        for ((index, line) in lines.withIndex()) {
            if (!line.startsWith(STREAM)) continue
            val fields = attributes(line)
            fun lostGroup(type: String): Boolean {
                val id = fields[type] ?: return false
                return groupLines[type to id]?.all { it in skipped } ?: true
            }
            if (lostGroup("AUDIO") || lostGroup("VIDEO")) skipped.add(index)
            if (lostGroup("SUBTITLES")) {
                // Optional text failing should not remove the picture and its audio.
                replacements[index] = STREAM + attribute.findAll(line.substringAfter(':'))
                    .filter { it.groupValues[1] != "SUBTITLES" }
                    .joinToString(",") { it.value.removePrefix(",") }
            }
            if (index in skipped) skipped.add(index + 1)
        }
        if (uriLines.none { it !in skipped }) throw IOException("No compatible Pluto TV HLS rendition.")
        val playlist = if (skipped.isEmpty() && replacements.isEmpty()) root else root.copy(
            text = lines.mapIndexedNotNull { i, line -> if (i in skipped) null else replacements[i] ?: line }
                .joinToString("\n", postfix = "\n")
        )
        return PlaybackSession(credentials, playlist, compatible)
    }

    private fun playlistUrl(base: HttpUrl, value: String, credentials: PlutoPlayback): HttpUrl? =
        base.resolve(value)?.takeIf { safeUrl(it, credentials) && it.encodedPath.endsWith(".m3u8", true) }

    private fun safeUrl(url: HttpUrl, credentials: PlutoPlayback): Boolean {
        val token = credentials.authorization.removePrefix("Bearer ")
        return url.isWebAddress() && token.isNotBlank() && !url.toString().contains(token) &&
            url.query?.contains(token) != true && url.pathSegments.none { it.contains(token) }
    }

    private suspend fun fetch(credentials: PlutoPlayback, start: HttpUrl): Playlist {
        var url = start
        var allowBearer = needsPlutoAuthorization(credentials.url, url)
        repeat(4) {
            if (!safeUrl(url, credentials)) throw IOException("Invalid Pluto TV playlist address.")
            val request = Request.Builder().url(url).get()
            if (allowBearer) request.header("Authorization", credentials.authorization)
            when (val reply = readPlaylist(request.build())) {
                is PlaylistReply.Moved -> {
                    // A playlist can redirect to a CDN, but never probe a media or key resource.
                    val next = playlistUrl(url, reply.location, credentials)
                        ?: throw IOException("Invalid Pluto TV playlist redirect.")
                    allowBearer = allowBearer && needsPlutoAuthorization(credentials.url, next)
                    url = next
                }
                is PlaylistReply.Read -> return Playlist(url, reply.text)
            }
        }
        throw IOException("Too many Pluto TV playlist redirects.")
    }

    // Read the entire bounded response on OkHttp's worker. Cancelling preparation
    // interrupts DNS/connection/body work through the same Call, including redirects.
    private suspend fun readPlaylist(request: Request): PlaylistReply = suspendCancellableCoroutine { waiting ->
        val call = http.newCall(request)
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                waiting.resumeWithException(IOException("Pluto TV playlist request failed."))
            }

            override fun onResponse(call: Call, response: Response) {
                val reply = try {
                    response.use {
                        when {
                            it.isRedirect -> PlaylistReply.Moved(it.header("Location")
                                ?: throw IOException("Missing Pluto TV playlist redirect."))
                            !it.isSuccessful -> throw IOException("Pluto TV playlist returned HTTP ${it.code}.")
                            else -> {
                                val source = it.body.source()
                                if (source.request(MAX_PLAYLIST_BYTES + 1)) throw IOException("Pluto TV playlist exceeds size limit.")
                                PlaylistReply.Read(source.readUtf8())
                            }
                        }
                    }
                } catch (_: IOException) {
                    waiting.resumeWithException(IOException("Could not read the Pluto TV playlist."))
                    return
                }
                waiting.resume(reply)
            }
        })
    }
}

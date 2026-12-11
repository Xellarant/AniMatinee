// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.utils.ExtractorLink
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWavePlaybackTest {
    private val episode = "https://aniwave.si/example-episode-1-english-subbed/"
    private val player = "https://www.blogger.com/video.g?token=fixture"
    private val cdn = "https://fixture.googlevideo.com/videoplayback"

    private fun watchPage(embed: String) =
        """<iframe src="https://unrelated.invalid/"></iframe><div id="pembed"><iframe src="$embed"></iframe></div>"""

    // Keep the two JSON layers and HTML attribute escaping seen in the guest player.
    // Fixture URLs are inert. No live CDN signatures are stored in the test.
    private fun playerPage(response: String): String {
        val quoted = ObjectMapper().writeValueAsString(response)
        val payload = "%.@.null,null,null,null,null,null,null,[1,null,[],null,null,null,false,$quoted]]"
        val attribute = payload.replace("&", "&amp;").replace("\"", "&quot;")
        return """<c-wiz data-p="$attribute"></c-wiz>"""
    }

    private fun servePage(server: ServerSocket, pages: Map<String, String>): Pair<String, String?> =
        server.accept().use { socket ->
            socket.soTimeout = 10_000
            val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
            val path = reader.readLine().split(' ')[1]
            val headers = reader.lineSequence().takeWhile { it.isNotEmpty() }.toList()
            val agent = headers.singleOrNull { it.substringBefore(':').equals("User-Agent", ignoreCase = true) }
                ?.substringAfter(':')?.trim()
            val body = pages.getValue(path).toByteArray()
            val head = "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().apply {
                write(head.toByteArray(Charsets.US_ASCII))
                write(body)
                flush()
            }
            path to agent
        }

    @Test(timeout = 30_000)
    fun guestPagesAndBothPlaybackQualitiesUseTheSameUserAgent() = runBlocking {
        val expectedAgent = "AniMatinee-AniWave/1.0 (CloudStream)"
        val pages = mapOf(
            "/episode" to watchPage(player),
            "/player" to playerPage("""{"streamingData":{"formats":[
                {"url":"$cdn?sd","mimeType":"video/mp4","audioChannels":2,"height":360},
                {"url":"$cdn?hd","mimeType":"video/mp4","audioChannels":2,"height":720}
            ]}}"""),
        )
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10_000
            val requests = async(Dispatchers.IO) {
                List(pages.size) { servePage(server, pages) }
            }
            val paths = mapOf(episode to "/episode", player to "/player")
            val provider = AniWaveProvider { url ->
                aniWaveGuestPage("http://127.0.0.1:${server.localPort}${paths.getValue(url)}")
            }
            val links = mutableListOf<ExtractorLink>()
            assertTrue(provider.loadLinks(episode, false, { error("Unexpected subtitle") }, { links.add(it) }))

            assertEquals(listOf("/episode" to expectedAgent, "/player" to expectedAgent), requests.await())
            val formats = links.sortedBy { it.quality }.map { it.quality to it.url }
            assertEquals(listOf(360 to "$cdn?sd", 720 to "$cdn?hd"), formats)
            for (link in links) {
                assertEquals("User-Agent for ${link.quality}p", expectedAgent, link.headers["User-Agent"])
            }
        }
    }

    @Test(timeout = 15_000)
    fun cancellingGuestPageClosesAStalledHttpResponse() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5_000
            val bodyStarted = CompletableDeferred<Unit>()
            val peerSawClose = async(Dispatchers.IO) {
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    while (!reader.readLine().isNullOrEmpty()) { /* Consume the HTTP request headers. */ }
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\na".toByteArray(Charsets.US_ASCII))
                        flush()
                    }
                    bodyStarted.complete(Unit)
                    // Keep the second byte pending until cancellation closes the client connection.
                    try { reader.read() == -1 } catch (_: SocketException) { true }
                }
            }
            val page = launch { aniWaveGuestPage("http://127.0.0.1:${server.localPort}/stalled") }
            withTimeout(10_000L) {
                bodyStarted.await()
                page.cancel()
                assertTrue("The server still has an open HTTP connection", peerSawClose.await())
                page.join()
            }
        }
    }

    @Test
    fun resolvesCombinedFormatsAndRefreshesSignedUrlsOnEachLoad() = runBlocking {
        var loads = 0
        val resolver = AniWavePlayback { url ->
            when (url) {
                episode -> watchPage(player)
                player -> {
                    loads++
                    playerPage("""{"streamingData":{"formats":[
                        {"url":"$cdn?load=$loads\u0026quality=hd","mimeType":"video/mp4; codecs=\"avc1, mp4a\"","audioChannels":2,"height":720},
                        {"url":"$cdn?load=$loads\u0026quality=hd","mimeType":"video/mp4","audioChannels":2,"height":720},
                        {"url":"$cdn?silent","mimeType":"video/mp4","height":1080},
                        {"url":"https://fixture.googlevideo.com.invalid/videoplayback","mimeType":"video/mp4","audioChannels":2},
                        {"url":"$cdn?audio","mimeType":"audio/mp4","audioChannels":2}
                    ]}}""")
                }
                else -> error("Unexpected request")
            }
        }
        assertEquals(listOf(AniWaveStream("$cdn?load=1&quality=hd", 720)), resolver.resolve(episode))
        assertEquals(listOf(AniWaveStream("$cdn?load=2&quality=hd", 720)), resolver.resolve(episode))
    }

    @Test
    fun skipsUnsupportedEmbedsAndRejectsOtherOriginsBeforeFetching() = runBlocking {
        val requested = mutableListOf<String>()
        val resolver = AniWavePlayback { url ->
            requested += url
            watchPage("https://fembed.co/example")
        }
        for (url in listOf("https://aniwave.si.invalid/path", "http://aniwave.si/path", "https://user@aniwave.si/path")) {
            assertTrue(resolver.resolve(url).isEmpty())
        }
        assertTrue(resolver.resolve(episode).isEmpty())
        assertEquals(listOf(episode), requested)
    }

    @Test
    fun malformedUnavailableOrAdBackedPlayersYieldNoNativeLinks() = runBlocking {
        val streams = """"streamingData":{"formats":[{"url":"$cdn","mimeType":"video/mp4","audioChannels":2}]}"""
        for (page in listOf(
            "<html>Unavailable</html>",
            """<c-wiz data-p="%.@.broken"></c-wiz>""",
            playerPage("not JSON"),
            playerPage("""{$streams,"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""),
            playerPage("""{$streams,"adPlacements":[{}]}"""),
        )) {
            assertTrue(AniWavePlayback { if (it == episode) watchPage(player) else page }.resolve(episode).isEmpty())
        }
    }
}

package org.animatinee.pluto

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlutoHlsTest {
    // Synthetic HLS with the same master/media distinction as the live probe.
    // Key URIs use an inert host. These tests only parse text and compare origins.
    private fun media(key: String = "") = """
        #EXTM3U
        #EXT-X-TARGETDURATION:6
        $key
        #EXTINF:6.0,
        segment01.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    @Test
    fun clearAndIdentityAesMediaArePlayable() {
        assertTrue(compatibleHlsMedia(media()))
        assertTrue(compatibleHlsMedia(media("#EXT-X-KEY:METHOD=NONE")))
        assertTrue(compatibleHlsMedia(media("#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"")))
        assertTrue(compatibleHlsMedia(media("#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",KEYFORMAT=\"identity\"")))
    }

    @Test
    fun drmMalformedKeysAndMasterPlaylistsAreNotPlayableMedia() {
        val widevine = "KEYFORMAT=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\""
        assertFalse(compatibleHlsMedia(media("""#EXT-X-KEY:METHOD=SAMPLE-AES,URI="https://keys.invalid/key",$widevine""")))
        assertFalse(compatibleHlsMedia(media("""#EXT-X-KEY:METHOD=AES-128,URI="key.bin",$widevine""")))
        assertFalse(compatibleHlsMedia(media("#EXT-X-KEY:METHOD=AES-128")))
        assertFalse(compatibleHlsMedia("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=500000\nvariant.m3u8"))
        assertFalse(compatibleHlsMedia("<html>Unavailable</html>"))
    }

    @Test
    fun bearerIsRestrictedToManifestsOnTheOriginalHttpsOrigin() {
        val master = "https://stitcher.pluto.tv/v2/vod/master.m3u8".toHttpUrl()
        assertTrue(needsPlutoAuthorization(master, master))
        assertTrue(needsPlutoAuthorization(master, master.resolve("child.m3u8?session=fixture")!!))
        for (target in listOf(
            "https://cdn.invalid/child.m3u8",
            "https://other.pluto.tv/child.m3u8",
            "https://stitcher.pluto.tv:8443/v2/vod/child.m3u8",
            "http://stitcher.pluto.tv/v2/vod/child.m3u8",
            "https://stitcher.pluto.tv/v2/vod/key.bin",
            "https://stitcher.pluto.tv/v2/vod/segment01.ts",
        )) {
            assertFalse(target, needsPlutoAuthorization(master, target.toHttpUrl()))
        }
    }

    @Test
    fun redirectedMasterKeepsAesRenditionAndSendsNoBearerToTheCdn() = runBlocking {
        val origin = "https://stitcher.pluto.tv/v2/vod/master.m3u8".toHttpUrl()
        val master = "https://cdn.invalid/show/master.m3u8?ticket=fixture-ticket"
        val bearer = "Bearer fixture.guest.token"
        val audio = media("#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"")
            .replace("#EXTINF:6.0,", "#EXT-X-CUE-OUT:6\n#EXTINF:6.0,")
            .replace("#EXT-X-ENDLIST", "#EXT-X-CUE-IN\n#EXT-X-ENDLIST")
        val audioGroup = "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Fixture Audio\",DEFAULT=YES,URI=\"audio.m3u8\""
        val requests = CopyOnWriteArrayList<Request>()
        val upstream = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            val body = when (request.url.encodedPath) {
                origin.encodedPath -> {
                    response.code(302).header("Location", master)
                    ""
                }
                "/show/master.m3u8" -> {
                    response.code(200)
                    "#EXTM3U\n$audioGroup\n#EXT-X-STREAM-INF:BANDWIDTH=1000000,AUDIO=\"a\"\naes.m3u8\n" +
                        "#EXT-X-STREAM-INF:BANDWIDTH=2000000\ndrm.m3u8\n"
                }
                "/show/audio.m3u8" -> {
                    response.code(200)
                    audio
                }
                "/show/aes.m3u8" -> {
                    response.code(200)
                    media("#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"")
                }
                "/show/drm.m3u8" -> {
                    response.code(200)
                    media("#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"drm.key\"")
                }
                else -> error("Unexpected HLS request to ${request.url.encodedPath}")
            }
            response.message("Fixture").body(body.toResponseBody("application/vnd.apple.mpegurl".toMediaType())).build()
        }.build()
        val hls = PlutoHls(upstream)
        val handle = hls.resolve(PlutoPlayback(origin, bearer))
        assertEquals(bearer, requests.first().header("Authorization"))
        assertEquals(setOf("/show/master.m3u8", "/show/audio.m3u8", "/show/aes.m3u8", "/show/drm.m3u8"),
            requests.drop(1).map { it.url.encodedPath }.toSet())
        assertTrue(requests.drop(1).all { it.url.host == "cdn.invalid" && it.header("Authorization") == null })
        assertFalse(handle.contains("fixture"))
        val mediaRequests = mutableListOf<Request>()
        val player = OkHttpClient.Builder()
            .addInterceptor(requireNotNull(hls.interceptorFor(handle)))
            .addInterceptor { chain ->
                val request = chain.request()
                require(request.url.encodedPath in setOf("/show/key.bin", "/show/segment01.ts"))
                mediaRequests.add(request)
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                    .body("fixture bytes".toResponseBody()).build()
            }
            .build()
        val masterUrl = player.newCall(Request.Builder().url(handle).build()).execute().use { response ->
            assertEquals(master, response.request.url.toString())
            val text = response.body.string()
            assertTrue(text.contains(audioGroup))
            assertTrue(text.contains("aes.m3u8"))
            assertFalse(text.contains("drm.m3u8"))
            response.request.url
        }
        val audioUrl = requireNotNull(masterUrl.resolve("audio.m3u8"))
        val mediaUrl = player.newCall(Request.Builder().url(audioUrl).build()).execute().use { response ->
            assertEquals(audio, response.body.string())
            response.request.url
        }
        for (relative in listOf("key.bin", "segment01.ts")) {
            val url = requireNotNull(mediaUrl.resolve(relative))
            val request = Request.Builder().url(url).header("Authorization", bearer).build()
            player.newCall(request).execute().close()
        }
        assertEquals(2, mediaRequests.size)
        assertTrue(mediaRequests.all { it.url.host == "cdn.invalid" && it.header("Authorization") == null })
    }
}

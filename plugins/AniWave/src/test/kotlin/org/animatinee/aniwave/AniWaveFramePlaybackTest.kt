// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.extractorApis
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class AniWaveFramePlaybackTest {
    private val frame = "https://strm.cx/stream/anilist/21/1/sub?color=5a2e98&autoplay=1"
    private val media = "https://cdn.test/master.m3u8?delivery=unchanged%2Bvalue"
    private val config = """<script id="strmcx-stream" type="application/json">
        {"src":"$media","src_type":"application/x-mpegurl","tracks":[
          {"file":"https://cdn.test/english.jpeg","label":"English","kind":"subtitles"},
          {"file":"https://cdn.test/es.jpeg","lang":"es","kind":"subtitles"},
          {"file":"https://cdn.test/thumb.jpeg","label":"Preview","kind":"thumbnails"}],
          "thumbnails":"https://cdn.test/thumb.jpeg"}</script>"""

    private fun text(field: Int, value: String): ByteArray {
        val bytes = value.toByteArray()
        require(bytes.size < 128)
        return byteArrayOf((field * 8 + 2).toByte(), bytes.size.toByte()) + bytes
    }
    private fun message(field: Int, bytes: ByteArray) = byteArrayOf((field * 8 + 2).toByte(), bytes.size.toByte()) + bytes
    private fun reply(audio: String = "sub", episode: Int = 1, url: String = frame): ByteArray =
        byteArrayOf(8, 1, 16, episode.toByte()) + text(3, audio) + text(4, "vm") +
            message(5, text(1, "vm") + text(2, "Vidstream-1") + text(3, audio) + byteArrayOf(32, 1) + text(5, "frame")) +
            message(6, text(1, url) + text(2, "Auto") + text(4, "frame")) + text(11, "frame")

    private fun megaPage(id: String = "123") = """
        <div data-id="$id"></div>
        <script>const route = "/stream/getSourcesNew"; /* getSources AES-CBC */</script>
    """.trimIndent()

    private fun encrypted(value: String): String {
        val key = "i?LMTAx0Q6,:}50U".toByteArray(StandardCharsets.UTF_8).copyOf(32)
        val iv = "W0;27ToaUpl_P%'c".toByteArray(StandardCharsets.UTF_8).copyOf(16)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
            cipher.doFinal(value.toByteArray(StandardCharsets.UTF_8)),
        )
    }

    @Test fun catalogDelegatesOnlyMatchingFramesToInstalledPlayer() = runBlocking<Unit> {
        val embed = "https://megaplay.buzz/stream/ani/186789/2/sub"
        var calls = 0
        val api = object : ExtractorApi() {
            override val mainUrl = "https://megaplay.buzz"
            override val name = "Test player"
            override val requiresReferer = true
            override suspend fun getUrl(url: String, referer: String?, subtitleCallback: (SubtitleFile) -> Unit,
                                        callback: (ExtractorLink) -> Unit) {
                calls++
                assertEquals(embed, url)
                callback(newExtractorLink(name, name, media, ExtractorLinkType.M3U8))
            }
        }
        extractorApis.add(api)
        try {
            val playback = AniWaveCxPlayback(getFrame = { error("Unexpected fetch") }) { reply(episode = 2, url = embed) }
            assertTrue(playback.resolve(186789, 3, false, "").streams.isEmpty())
            assertEquals(media, playback.resolve(186789, 2, false, "").streams.single().url)
            assertEquals(1, calls)
        } finally {
            extractorApis.remove(api)
        }
    }

    @Test fun protobufFrameResponseResolvesPlainPublishedHlsAndCaptions() = runBlocking<Unit> {
        var posts = 0
        val resolver = AniWaveCxPlayback(getFrame = { url -> assertEquals(frame, url); config }) { bytes ->
            posts++
            // The minimal request has exactly ID, episode and audio; no verification token.
            assertTrue(bytes.contentEquals(byteArrayOf(8, 21, 16, 1, 26, 3, 115, 117, 98)))
            reply()
        }
        val result = resolver.resolve(21, 1, false, "")
        assertEquals(1, posts)
        assertEquals(media, result.streams.single().url)
        assertEquals("Vidstream-1", result.streams.single().server)
        assertEquals("https://strm.cx/", result.streams.single().referer)
        assertEquals(ANIWAVE_BROWSER_USER_AGENT, result.streams.single().headers["User-Agent"])
        assertEquals("https://strm.cx", result.streams.single().headers["Origin"])
        assertEquals("https://strm.cx/", result.streams.single().headers["Referer"])
        assertEquals(listOf("English", "es"), result.subtitles.map { it.language })
        assertTrue(result.subtitles.all { it.headers == result.streams.single().headers })
        assertTrue(result.subtitles.none { it.url.contains("thumb") })
    }

    @Test fun wrongEpisodeAudioHostAndCredentialsCannotFetchAnUnrelatedFrame() = runBlocking<Unit> {
        val resolver = AniWaveFramePlayback { error("Unexpected frame request") }
        for (value in listOf(
            frame.replace("/21/", "/900/"), frame.replace("/1/sub", "/2/sub"), frame.replace("/sub?", "/dub?"),
            frame.replace("strm.cx", "other.test"), frame.replace("https://", "http://"),
            frame.replace("https://", "https://guest@"), frame.replace("https://", "https://@"),
        )) assertTrue(resolver.resolve(value, 21, 1, "sub", "Test").streams.isEmpty())
        var fetched = false
        val wrongReply = AniWaveCxPlayback(getFrame = { fetched = true; config }) { reply(audio = "dub") }
        assertTrue(wrongReply.resolve(21, 1, false, "").streams.isEmpty())
        assertTrue(!fetched)
    }

    @Test fun unavailableOrInvalidConfigurationDoesNotBecomeAStream() = runBlocking<Unit> {
        for (html in listOf(
            "<html><script src='player.js'></script></html>",
            "<script id='strmcx-stream'>{\"detail\":\"Verification required\"}</script>",
            "<script id='strmcx-stream'>invalid</script>",
            config.replace("application/x-mpegurl", "text/html"),
            config.replace(media, "https://guest@cdn.test/master.m3u8"),
            config.replace(media, "http://cdn.test/master.m3u8"),
        )) {
            assertTrue(AniWaveFramePlayback { html }.resolve(frame, 21, 1, "sub", "Test").streams.isEmpty())
        }
        assertTrue(AniWaveFramePlayback { throw IOException("Offline") }.resolve(frame, 21, 1, "sub", "Test").streams.isEmpty())
    }

    @Test fun frameCancellationPropagates() {
        assertThrows(CancellationException::class.java) {
            runBlocking { AniWaveFramePlayback { throw CancellationException("Closed") }.resolve(frame, 21, 1, "sub", "Test") }
        }
    }

    @Test fun publishedDubFrameCountsAsAvailableWhenItContainsNativeHls() = runBlocking<Unit> {
        val dubFrame = frame.replace("/sub?", "/dub?")
        val resolver = AniWaveCxPlayback(getFrame = { config }) {
            // Use the same normal frame response with the requested audio edition.
            reply(audio = "dub", url = dubFrame)
        }
        assertTrue(resolver.hasDub(21, 1, ""))
    }

    @Test fun megaPlayPrefersPlainSourcesAndSendsThePlayerReferer() = runBlocking<Unit> {
        val player = "https://megaplay.buzz/stream/s-2/123/sub?token=private"
        val calls = mutableListOf<String>()
        val resolver = AniWaveFramePlayback(
            get = { megaPage() },
            fetch = { url, referer ->
                calls += "$url|$referer"
                """{"sources":{"file":"https://cdn.test/mega.m3u8"},"enc":"not decryptable"}"""
            },
        )
        val result = resolver.resolve(player, 21, 1, "sub", "MegaPlay")
        assertEquals("https://cdn.test/mega.m3u8", result.streams.single().url)
        assertTrue(result.streams.single().hls)
        assertTrue(calls.single().contains("id=123&id=123&type=sub"))
        assertTrue(calls.single().endsWith("|$player"))
    }

    @Test fun megaPlayDecryptsEncryptedSourcesAndFallsBackToLegacyMp4() = runBlocking<Unit> {
        val player = "https://megaplay.buzz/stream/s-2/123/dub"
        val calls = mutableListOf<String>()
        val encryptedResponse = """{"enc":"${encrypted("""{"file":"https://cdn.test/encrypted.m3u8"}""")}"}"""
        val resolver = AniWaveFramePlayback(
            get = { megaPage() },
            fetch = { url, _ ->
                calls += url
                encryptedResponse
            },
        )
        val result = resolver.resolve(player, 21, 1, "dub", "MegaPlay")
        assertEquals("https://cdn.test/encrypted.m3u8", result.streams.single().url)
        assertTrue(result.streams.single().hls)
        assertTrue(calls.first().contains("getSourcesNew"))
    }

    @Test fun megaPlayFallsBackToLegacyRouteWithAnMp4() = runBlocking<Unit> {
        val player = "https://megaplay.buzz/stream/s-2/123/dub"
        val calls = mutableListOf<String>()
        val result = AniWaveFramePlayback(
            get = { megaPage() },
            fetch = { url, _ ->
                calls += url
                if (url.toHttpUrl().encodedPath.endsWith("New")) """{"enc":"too-short"}"""
                else """{"sources":{"file":"https://cdn.test/video.mp4"}}"""
            },
        ).resolve(player, 21, 1, "dub", "MegaPlay")
        assertEquals("https://cdn.test/video.mp4", result.streams.single().url)
        assertTrue(!result.streams.single().hls)
        assertTrue(calls.last().contains("getSources"))
    }

    @Test fun undecryptableMegaPlayPayloadBecomesFrameFailure() = runBlocking<Unit> {
        val result = AniWaveFramePlayback(
            get = { megaPage() },
            fetch = { _, _ -> """{"enc":"too-short"}""" },
        ).resolve("https://megaplay.buzz/stream/s-2/123/sub", 21, 1, "sub", "MegaPlay")
        assertTrue(result.streams.isEmpty())
        assertEquals(AniWaveStage.FRAME, result.failures.single().stage)
    }

    @Test fun retiredVidCloudDomainsAreRejectedBeforeNetworkAccess() = runBlocking<Unit> {
        val playback = AniWaveFramePlayback { throw AssertionError("Unexpected frame request") }
        for (host in listOf("vidcloud.stream", "vidcloud.pro")) {
            val result = playback.resolve("https://$host/embed/123", 21, 1, "sub", "VidCloud")
            assertTrue(result.streams.isEmpty())
            assertEquals(AniWaveStage.FRAME, result.failures.single().stage)
            assertTrue(host !in frameHosts())
        }
        for (host in listOf("vidcloud.se", "vidcloud.co", "videostr.net")) {
            assertEquals(AniWaveFrameKind.VID_CLOUD, frameKind(host))
        }
    }

    @Test fun vidCloudUsesBothNonceShapesAndKeepsPlayerReferer() = runBlocking<Unit> {
        val player = "https://vidcloud.co/embed/123"
        for (nonce in listOf("a".repeat(48), listOf("b".repeat(16), "c".repeat(16), "d".repeat(16)).joinToString(""))) {
            val page = """<div id="episode-player" data-id="file-123"></div><script>$nonce</script>"""
            var request = ""
            var referer = ""
            val result = AniWaveFramePlayback(
                get = { page },
                fetch = { url, from ->
                    request = url
                    referer = from
                    """{"sources":{"file":"https://cdn.test/video.m3u8"}}"""
                },
            ).resolve(player, 21, 1, "sub", "VidCloud")
            assertEquals("https://cdn.test/video.m3u8", result.streams.single().url)
            assertTrue(request.contains("_k=$nonce"))
            assertEquals(player, referer)
        }
    }

    @Test fun frameSubrequestCancellationPropagates() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                AniWaveFramePlayback(
                    get = { megaPage() },
                    fetch = { _, _ -> throw CancellationException("closed") },
                ).resolve("https://megaplay.buzz/stream/s-2/123/sub", 21, 1, "sub", "MegaPlay")
            }
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AniWaveRegisteredPlayerTest {
    private val origin = URI("https://aniwave.bz/")
    private val frame = "https://megaplay.buzz/stream/ani/186789/2/sub"
    private fun match(url: String) = AniWaveRegisteredPlayer.match(url, origin, 186789, 2, "sub")

    @Test fun requiresExactEpisodeAudioAndCatalogNamespace() {
        assertNotNull(match(frame))
        assertNotNull(match("https://ani.pm/embed/ani/186789/2/sub?autoplay=1"))
        assertNotNull(match("https://vidcloud.se/s-2/61023/2/sub?autostart=1"))
        for (url in listOf(
            frame.replace("https:", "http:"), frame.replace("buzz", "buzz.example"),
            frame.replace("186789", "61023"), frame.replace("/2/", "/3/"),
            frame.replace("/sub", "/dub"), frame + "?secret=private",
            "https://vidcloud.se/s-2/186789/2/sub?autostart=1",
            "https://megaplay.buzz/stream/s-2/123/sub",
        )) assertNull(match(url))
    }

    @Test fun megaPlayPreservesExplicitHlsAndCaptionHeaders() = runBlocking {
        val result = requireNotNull(match(frame)!!.directSources { url, ref, ajax ->
            if (!ajax) {
                assertEquals(frame, url)
                assertEquals(origin.toString(), ref)
                """<div id="megaplay-player" data-id="42" data-realid="77"></div>"""
            } else {
                assertEquals(frame, ref)
                assertEquals("https://megaplay.buzz/stream/getSources?id=42&type=sub", url)
                """{"sources":{"file":"https://cdn.test/master.m3u8?a=x%2By"},"tracks":[
                   {"kind":"captions","file":"https://cdn.test/en.vtt","label":"English"},
                   {"kind":"thumbnails","file":"https://cdn.test/thumb.vtt","label":"Thumb"}]}"""
            }
        })
        val stream = result.streams.single()
        assertEquals("https://cdn.test/master.m3u8?a=x%2By", stream.url)
        assertEquals("https://megaplay.buzz/", stream.referer)
        assertEquals("English", result.subtitles.single().language)
        assertEquals(stream.headers, result.subtitles.single().headers)
    }

    @Test fun megaPlayRejectsInvalidIdsEncryptedOnlyAndInsecureResponses() = runBlocking {
        val player = requireNotNull(match(frame))
        val bad = player.directSources { _, _, ajax ->
            assertFalse(ajax)
            """<div id="megaplay-player" data-id="42&amp;type=dub"></div>"""
        }
        assertEquals(AniWaveProblem.INVALID, bad!!.failures.single().problem)
        for ((body, reason) in listOf(
            """{"enc":"private"}""" to AniWaveProblem.ENCRYPTED,
            """{"sources":{"file":"http://cdn.test/master.m3u8"}}""" to AniWaveProblem.NO_SOURCES,
            """{"sources":{"file":"https://cdn.test/page?fake=.m3u8"}}""" to AniWaveProblem.NO_SOURCES,
            "html" to AniWaveProblem.INVALID,
        )) {
            val result = player.directSources { _, _, ajax ->
                if (ajax) body else """<div id="megaplay-player" data-id="42"></div>"""
            }!!
            assertTrue(result.streams.isEmpty())
            assertEquals(reason, result.failures.single().problem)
            assertFalse(result.failures.single().message.contains("private"))
        }
    }

    @Test fun vidCloudReadsOnlyTheAdvertisedFrameAndFiltersSources() = runBlocking {
        val url = "https://vidcloud.se/s-2/61023/2/sub?autostart=1"
        val player = requireNotNull(match(url))
        val result = player.directSources { requested, ref, ajax ->
            assertEquals(url, requested)
            assertEquals(origin.toString(), ref)
            assertFalse(ajax)
            """{"sources":[{"file":"https://cdn.test/list.m3u8?x=1"},
                {"file":"http://cdn.test/untrusted.m3u8"},{"file":"https://cdn.test/list.m3u8?x=1"}],
                "tracks":[{"kind":"captions","label":"English","file":"https://cdn.test/en.vtt"}]}"""
        }!!
        val link = result.streams.single()
        assertEquals("VidCloud", link.server)
        assertEquals("https://cdn.test/list.m3u8?x=1", link.url)
        assertEquals("https://vidcloud.se/", link.referer)
        assertEquals(link.headers, result.subtitles.single().headers)
        val denied = player.directSources { _, _, _ ->
            throw AniWaveRequestException(AniWaveFailure.at(AniWaveStage.FRAME, url, AniWaveProblem.HTTP, 403))
        }!!
        assertEquals(403, denied.failures.single().status)
        assertTrue(denied.streams.isEmpty())
        val html = player.directSources { _, _, _ -> "<iframe src='https://unrelated.test/'></iframe>" }!!
        assertEquals(AniWaveProblem.NO_SOURCES, html.failures.single().problem)
    }

    private fun fixture(host: String, action: suspend ((SubtitleFile) -> Unit, (ExtractorLink) -> Unit) -> Unit) =
        object : ExtractorApi() {
            override val mainUrl = "https://$host"
            override val name = "Fixture"
            override val requiresReferer = true
            override suspend fun getUrl(url: String, referer: String?, subtitleCallback: (SubtitleFile) -> Unit,
                                        callback: (ExtractorLink) -> Unit) {
                assertEquals(frame, url)
                assertEquals(origin.toString(), referer)
                action(subtitleCallback, callback)
            }
        }

    @Test fun exactRegisteredPlayerPreservesHlsHeadersAndCaptions() = runBlocking {
        val player = requireNotNull(match(frame))
        val api = fixture("megaplay.buzz") { subtitle, link ->
            subtitle(newSubtitleFile("English", "https://media.test/track.vtt"))
            link(newExtractorLink("Test", "Test", "https://media.test/stream.m3u8", ExtractorLinkType.M3U8) {
                headers = mapOf("Origin" to "https://megaplay.buzz")
                referer = "https://megaplay.buzz/"
                quality = 720
            })
        }
        val other = fixture("megaplay.buzz.invalid") { _, _ -> fail("Wrong extractor") }
        val result = requireNotNull(player.resolve(listOf(api, other)))
        assertEquals("https://media.test/stream.m3u8", result.streams.single().url)
        assertEquals("https://megaplay.buzz", result.streams.single().headers["Origin"])
        assertEquals("https://megaplay.buzz/", result.streams.single().referer)
        assertEquals("720p", result.streams.single().quality)
        assertEquals("English", result.subtitles.single().language)
    }

    @Test fun aniPmUsesAnInstalledExactExtractorAndHasNoGuessedDirectApi() = runBlocking {
        val aniPmFrame = "https://ani.pm/embed/ani/186789/2/sub?autoplay=1"
        val player = requireNotNull(AniWaveRegisteredPlayer.match(aniPmFrame, origin, 186789, 2, "sub"))
        assertEquals(AniWaveFrameKind.ANI_PM, frameKind("ani.pm"))
        val api = object : ExtractorApi() {
            override val mainUrl = "https://ani.pm"
            override val name = "AniPM"
            override val requiresReferer = true
            override suspend fun getUrl(
                url: String,
                referer: String?,
                subtitleCallback: (SubtitleFile) -> Unit,
                callback: (ExtractorLink) -> Unit,
            ) {
                assertEquals(aniPmFrame, url)
                assertEquals(origin.toString(), referer)
                callback(newExtractorLink(name, name, "https://media.test/anipm.m3u8", ExtractorLinkType.M3U8))
            }
        }

        val extracted = requireNotNull(player.resolve(listOf(api)))
        assertEquals("https://media.test/anipm.m3u8", extracted.streams.single().url)
        var directCalls = 0
        val direct = requireNotNull(player.directSources { _, _, _ ->
            directCalls++
            error("ani.pm must not use an undocumented direct response")
        })
        assertEquals(0, directCalls)
        assertEquals(AniWaveProblem.NO_SOURCES, direct.failures.single().problem)
    }

    @Test fun absentFailedAndInsecureExtractorsSupplyNoLinks() = runBlocking {
        val player = requireNotNull(match(frame))
        assertNull(player.resolve(emptyList()))
        assertNull(player.resolve(listOf(fixture("megaplay.buzz") { _, _ -> error("unavailable") })))
        assertNull(player.resolve(listOf(fixture("megaplay.buzz") { _, emit ->
            emit(newExtractorLink("Test", "Test", "http://media.test/list.m3u8", ExtractorLinkType.M3U8))
        })))
    }

    @Test fun cancellationPropagates() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                requireNotNull(match(frame)).resolve(listOf(fixture("megaplay.buzz") { _, _ -> throw CancellationException() }))
            }
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.MainPageRequest
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveDiagnosticsTest {
    private val secretUrl = "https://user:password@cdn.test/private/video.m3u8?token=secret#bookmark"
    private fun rejected(stage: AniWaveStage, url: String = secretUrl, code: Int = 403): AniWaveRequestException {
        val response = Response.Builder().request(Request.Builder().url(url).header("Cookie", "session=secret").build())
            .protocol(Protocol.HTTP_1_1).code(code).message("Untrusted response text").build()
        return assertThrows(AniWaveRequestException::class.java) { response.requireAniWaveSuccess(stage) }
    }

    @Test fun httpDiagnosticsContainStageHostnameAndStatusWithoutRequestSecrets() {
        for (stage in AniWaveStage.entries) {
            val error = rejected(stage)
            assertEquals("AniWave ${stage.label}: request rejected (cdn.test; HTTP 403).", error.message)
            assertNull(error.cause)
            assertFalse(error.toString().contains("secret"))
            assertFalse(error.toString().contains("private"))
            assertFalse(error.toString().contains("password"))
        }
    }

    @Test fun connectionErrorsDiscardOriginalMessagesAndPreserveCancellation() {
        val error = assertThrows(AniWaveRequestException::class.java) {
            runBlocking { aniWaveFetch(AniWaveStage.FRAME, secretUrl) { throw IOException("GET $secretUrl; session=secret") } }
        }
        assertEquals("AniWave player frame: connection failed (cdn.test).", error.message)
        assertNull(error.cause)
        assertThrows(CancellationException::class.java) {
            runBlocking { aniWaveFetch(AniWaveStage.PLAYER, secretUrl) { throw CancellationException("closed") } }
        }
    }

    @Test fun dnsTlsAndTimeoutFailuresRemainDistinctWithoutExposingCauseText() {
        for ((source, reason) in listOf(
            UnknownHostException(secretUrl) to AniWaveProblem.DNS,
            SSLHandshakeException(secretUrl) to AniWaveProblem.TLS,
            SocketTimeoutException(secretUrl) to AniWaveProblem.TIMEOUT,
        )) {
            val error = assertThrows(AniWaveRequestException::class.java) {
                runBlocking { aniWaveFetch(AniWaveStage.MANIFEST, secretUrl) { throw source } }
            }
            assertEquals(reason, error.failure.problem)
            assertNull(error.cause)
            assertFalse(error.message.orEmpty().contains("secret"))
        }
    }

    @Test fun playerTransportFailureKeepsItsStageAndDoesNotRequestFrames() = runBlocking {
        val upstream = rejected(AniWaveStage.WATCH, "https://aniwave.cx/watch/21/ep-1?secret=x", 503)
        val resolver = AniWaveCxPlayback(getFrame = { error("No frame request after watch failure") }) { throw upstream }
        val result = resolver.resolve(21, 1, true, "One Piece")
        assertTrue(result.streams.isEmpty())
        assertEquals(listOf(upstream.failure), result.failures)
        val offline = AniWaveCxPlayback { throw IOException(secretUrl) }.resolve(21, 1, false, "")
        assertEquals(AniWaveProblem.CONNECTION, offline.failures.single().problem)
    }

    @Test fun malformedMismatchedAndUnavailableRepliesAreDistinct() = runBlocking {
        val malformed = AniWaveCxPlayback { byteArrayOf(0x3a, 0x7f) }.resolve(21, 1, false, "")
        assertEquals(AniWaveProblem.INVALID, malformed.failures.single().problem)
        val mismatched = AniWaveCxPlayback { byteArrayOf(8, 1, 16, 2, 26, 3, 115, 117, 98) }.resolve(21, 1, false, "")
        assertEquals(AniWaveProblem.MISMATCH, mismatched.failures.single().problem)
        val unavailable = AniWaveCxPlayback { byteArrayOf(8, 0) }.resolve(21, 1, false, "")
        assertEquals(AniWaveProblem.UNAVAILABLE, unavailable.failures.single().problem)
    }

    @Test fun frameFailuresKeepHttpDetailsAndClassifyInvalidConfiguration() = runBlocking {
        val url = "https://strm.cx/stream/anilist/21/1/sub?secret=x"
        val upstream = rejected(AniWaveStage.FRAME, url, 502)
        val failed = AniWaveFramePlayback { throw upstream }.resolve(url, 21, 1, "sub", "Test")
        assertEquals(listOf(upstream.failure), failed.failures)
        val malformed = AniWaveFramePlayback { "<script id='strmcx-stream'>invalid</script>" }.resolve(url, 21, 1, "sub", "Test")
        assertEquals(AniWaveProblem.INVALID, malformed.failures.single().problem)
        assertEquals(AniWaveStage.FRAME, malformed.failures.single().stage)
    }

    @Test fun providerReportsPlayerFailureInsteadOfClaimingDubIsMissing() {
        val failure = rejected(AniWaveStage.PLAYER, "https://aniwave.cx/api/p", 503).failure
        val provider = AniWaveProvider({ error("No catalog required") }, { _, _ -> error("No search required") }) { _, _, _, _, _ ->
            AniWaveCxOptions(failures = listOf(failure))
        }
        val error = assertThrows(ErrorLoadingException::class.java) {
            runBlocking { provider.loadLinks("https://aniwave.cx/watch/21/ep-1#dub", false, {}, {}) }
        }
        assertEquals(failure.message, error.message)
        assertNull(error.cause)
    }

    @Test fun failedAudioEditionDoesNotHideSuccessfulAlternativeOrLeaveStaleErrors() = runBlocking {
        val failure = rejected(AniWaveStage.PLAYER, "https://aniwave.cx/api/p", 503).failure
        var failDub = true
        val provider = AniWaveProvider({ error("No catalog required") }, { _, _ -> error("No search required") }) { _, _, dub, _, _ ->
            if (dub && failDub) AniWaveCxOptions(failures = listOf(failure))
            else AniWaveCxOptions(streams = listOf(AniWaveCxStream("https://cdn.test/$dub.m3u8", "Test", "Auto")))
        }
        var links = 0
        assertTrue(provider.loadLinks("https://aniwave.cx/watch/21/ep-1", false, {}, { links++ }))
        assertEquals(1, links)
        failDub = false
        assertTrue(provider.loadLinks("https://aniwave.cx/watch/21/ep-1#dub", false, {}, { links++ }))
        assertEquals(2, links)
    }

    @Test fun catalogErrorsReachHomeSearchAndDetailButKnownSearchFallbackRemainsUsable() {
        val error = rejected(AniWaveStage.CATALOG, "https://aniwave.cx/api/anilist?secret=x", 429)
        val provider = AniWaveProvider({ throw error }, { _, _ -> throw error })
        for (operation in listOf<suspend () -> Any?>(
            { provider.load("https://aniwave.cx/watch/21/ep-1") },
            { provider.search("unlisted title") },
            { provider.getMainPage(1, MainPageRequest("English Dubbed", "DUBBED", false)) },
        )) {
            val failure = assertThrows(ErrorLoadingException::class.java) { runBlocking { operation() } }
            assertEquals(error.message, failure.message)
            assertNull(failure.cause)
        }
        runBlocking { assertTrue(provider.search("Death Note").isNotEmpty()) }
    }

    @Test fun streamSourcePageFailureIsReportedBeforeMatching() {
        val upstream = rejected(AniWaveStage.CATALOG, "https://aniwaves.stream/watch/one-piece-81553", 503)
        val provider = AniWaveProvider({ throw upstream }, { _, _ -> error("No search after source-page failure") })
        val failure = assertThrows(ErrorLoadingException::class.java) {
            runBlocking { provider.load("https://aniwaves.stream/watch/one-piece-81553#sub") }
        }
        assertEquals(upstream.message, failure.message)
    }

    @Test fun nativeStreamDetailSurvivesOptionalCrossCatalogMetadataOutage() {
        val html = """<div id="watch-page" data-id="81553" data-slug="one-piece-81553">
            <div id="w-episodes"><div class="episodes"><a href="/watch/one-piece-81553/ep-1" data-num="1">1</a></div></div>
            <div id="w-info"><div class="binfo"><div class="info"><h1 class="title">One Piece</h1>
            <div class="bmeta"><div class="meta"><div>Type: <span>TV</span></div>
            <div>Premiered: <span>Fall 1999</span></div></div></div></div></div></div></div>"""
        val upstream = rejected(AniWaveStage.CATALOG, "https://aniwave.cx/api-proxy/info/21?source=anilist", 503)
        val provider = AniWaveProvider({ url -> if (url.startsWith("https://aniwaves.stream/")) html else throw upstream },
            { _, _ -> error("Do not mask the verified detail outage with another search") })
        val detail = runBlocking {
            provider.load("https://aniwaves.stream/watch/one-piece-81553#sub") as com.lagradost.cloudstream3.AnimeLoadResponse
        }
        assertEquals("One Piece", detail.name)
        assertEquals(listOf(1), detail.episodes.values.flatten().map { it.episode })
    }

    @Test fun nativePlaybackFailureSurvivesAnUnavailableCrossCatalogFallback() = runBlocking {
        val html = """<div id="watch-page" data-id="1" data-slug="example-1" data-ep="1">
            <div id="w-info"><div class="binfo"><div class="info"><h1 class="title">Example</h1>
            <div class="bmeta"><div class="meta"><div>Type: <span>TV</span></div>
            <div>Premiered: <span>2024</span></div></div></div></div></div></div>
            <div id="w-episodes"><div class="episodes">
                <a href="/watch/example-1/ep-1" data-num="1">1</a>
            </div></div>
            <div id="w-servers">
                <li data-url="https://unsupported.invalid/e/fixture" data-type="sub">Fixture</li>
            </div>
        </div>"""
        val upstream = AniWaveRequestException(
            AniWaveFailure.at(AniWaveStage.CATALOG, "https://aniwave.bz/api/anilist", AniWaveProblem.TLS),
        )
        val provider = AniWaveProvider(
            get = { html },
            postJson = { _, _ -> throw upstream },
        )
        val failure = assertThrows(ErrorLoadingException::class.java) {
            runBlocking { provider.loadLinks("https://aniwaves.stream/watch/example-1/ep-1", false, {}, {}) }
        }

        assertTrue(failure.message.orEmpty().contains("unsupported.invalid"))
        assertFalse(failure.message.orEmpty().contains("aniwave.bz"))
    }

    @Test fun searchFailuresPreserveBothMetadataEndpointsWithoutResponseSecrets() {
        val proxy = AniWaveFailure.at(AniWaveStage.CATALOG, "https://aniwave.cx/api/anilist?token=secret",
            AniWaveProblem.HTTP, 429)
        val direct = AniWaveFailure.at(AniWaveStage.CATALOG, "https://graphql.anilist.co", AniWaveProblem.HTTP, 403)
        val provider = AniWaveProvider({ error("No catalog GET") }, { _, _ ->
            throw AniWaveRequestException(direct, listOf(proxy))
        })
        val error = assertThrows(ErrorLoadingException::class.java) { runBlocking { provider.search("unlisted title") } }
        assertTrue(error.message.orEmpty().contains("aniwave.cx; HTTP 429"))
        assertTrue(error.message.orEmpty().contains("graphql.anilist.co; HTTP 403"))
        assertFalse(error.message.orEmpty().contains("secret"))
    }
}

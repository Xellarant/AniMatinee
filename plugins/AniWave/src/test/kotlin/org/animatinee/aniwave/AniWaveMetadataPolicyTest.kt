// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AniWaveMetadataPolicyTest {
    private val proxy = "https://aniwave.cx/api/anilist"
    private val upstream = "https://graphql.anilist.co"
    private fun failure(url: String, code: Int, retry: Long? = null) = AniWaveRequestException(
        AniWaveFailure.at(AniWaveStage.CATALOG, url, AniWaveProblem.HTTP, code, retrySeconds = retry))

    @Test fun retryTimingAcceptsSecondsDatesAndResetButRejectsUntrustedText() {
        val now = Instant.parse("2026-12-21T12:00:00Z").toEpochMilli()
        assertEquals(120L, aniWaveRetrySeconds("120", null, now))
        assertEquals(60L, aniWaveRetrySeconds("Mon, 21 Dec 2026 12:01:00 GMT", null, now))
        assertEquals(60L, aniWaveRetrySeconds("Monday, 21-Dec-26 12:01:00 GMT", null, now))
        assertEquals(60L, aniWaveRetrySeconds("Mon Dec 21 12:01:00 2026", null, now))
        assertNull(aniWaveRetrySeconds("Mon, 21 Dec 2026 12:01:00 GMT token=secret", null, now))
        assertEquals(0L, aniWaveRetrySeconds("Mon, 21 Dec 2026 11:59:00 GMT", null, now))
        assertEquals(30L, aniWaveRetrySeconds(null, (now / 1000 + 30).toString(), now))
        assertNull(aniWaveRetrySeconds("-1", "session=secret", now))
        assertNull(aniWaveRetrySeconds("token=secret", null, now))
        assertEquals(Long.MAX_VALUE, aniWaveRetrySeconds(Long.MAX_VALUE.toString(), null, now))
    }

    @Test fun responseClassificationRetainsNeitherSecretsNorArbitraryHeaderOrBodyText() {
        val response = Response.Builder().request(Request.Builder().url("$proxy?token=secret").build())
            .protocol(Protocol.HTTP_1_1).code(403).message("private response")
            .header("Retry-After", "120").header("Server", "session=secret")
            .body("<html>cf-chl-token secret private title</html>".toResponseBody()).build()
        val error = assertThrows(AniWaveRequestException::class.java) { response.requireAniWaveSuccess(AniWaveStage.CATALOG) }
        response.close()
        assertEquals(AniWaveResponseHint.VERIFICATION, error.failure.hint)
        assertEquals(120L, error.failure.retrySeconds)
        assertNull(error.cause)
        for (secret in listOf("secret", "token", "private", "session", "<html>")) {
            assertFalse(error.message.orEmpty().contains(secret))
        }
        assertEquals(AniWaveResponseHint.SERVICE_DISABLED, aniWaveResponseHint(403, null,
            """{"errors":[{"message":"The AniList API has been temporarily disabled. token=secret"}]}"""))
        assertEquals(AniWaveResponseHint.GRAPHQL_ERROR, aniWaveResponseHint(200, null,
            """{"errors":[{"message":"private query rejected"}]}"""))
        assertEquals(AniWaveResponseHint.HTML_ERROR, aniWaveResponseHint(403, null, "<html>Forbidden</html>"))
        assertNull(aniWaveResponseHint(403, null, " ".repeat(8192) + "cf-chl-private"))
    }

    @Test fun proxyAndUpstreamFailuresAreBothAvailableWithoutRecursiveRetries() = runBlocking {
        val calls = mutableListOf<String>()
        val error = try {
            withAniListFallback(proxy) { url -> calls += url; throw failure(url, if (url == proxy) 429 else 403) }
        } catch (error: AniWaveRequestException) { error }
        assertEquals(listOf(proxy, upstream), calls)
        assertEquals(listOf(429, 403), error.failures.map { it.status })
        assertNull(error.cause)
    }

    @Test fun proxyCooldownAppliesAcrossRequestsWhileTheDocumentedUpstreamRemainsUsable() = runBlocking {
        var now = 0L
        val policy = AniListRequestPolicy(clock = { now }, pause = { now += it }, spacingMillis = 0)
        val calls = mutableListOf<String>()
        suspend fun fetch(url: String): String {
            calls += url
            if (url == proxy && now < 120_000) throw failure(url, 429, 120)
            return "ok"
        }
        assertEquals("ok", policy.request(proxy, ::fetch))
        now = 60_000
        assertEquals("ok", policy.request(proxy, ::fetch))
        now = 120_000
        assertEquals("ok", policy.request(proxy, ::fetch))
        assertEquals(listOf(proxy, upstream, upstream, proxy), calls)
    }

    @Test fun anUpstreamRateLimitIsRespectedWithoutAutomaticRetryOrAnotherOrigin() = runBlocking {
        var now = 0L
        val policy = AniListRequestPolicy(clock = { now }, spacingMillis = 0)
        val calls = mutableListOf<String>()
        suspend fun fetch(url: String): String {
            calls += url
            if (url == proxy) throw failure(url, 429, 120)
            if (now < 5_000) throw failure(url, 429, 5)
            return "recovered"
        }
        repeat(2) {
            try { policy.request(proxy, ::fetch); fail("Expected rate limit") } catch (_: AniWaveRequestException) { }
        }
        assertEquals(listOf(proxy, upstream), calls)
        now = 5_000
        assertEquals("recovered", policy.request(proxy, ::fetch))
        assertEquals(listOf(proxy, upstream, upstream), calls)
    }

    @Test fun accessDenialHasNoAutomaticFallbackAndPlaybackRequestsAreNotThrottled() = runBlocking {
        var now = 0L
        val policy = AniListRequestPolicy(clock = { now }, spacingMillis = 0)
        var calls = 0
        repeat(2) {
            try { policy.request(proxy) { calls++; throw failure(it, 403) } } catch (_: AniWaveRequestException) { }
        }
        assertEquals(1, calls)
        now = 60_000
        try { policy.request(proxy) { calls++; throw failure(it, 403) } } catch (_: AniWaveRequestException) { }
        assertEquals(2, calls)
        repeat(2) {
            try { policy.request("https://aniwave.cx/api/p") { calls++; throw failure(it, 429) } }
            catch (_: AniWaveRequestException) { }
        }
        assertEquals(4, calls)
    }

    @Test fun requestsArePacedAndCancellationDoesNotLeaveTheGateLocked() = runBlocking {
        var now = 0L
        var cancel = false
        val waits = mutableListOf<Long>()
        val policy = AniListRequestPolicy(clock = { now }, pause = {
            if (cancel) throw CancellationException("cancelled")
            waits += it; now += it
        })
        val starts = mutableListOf<Long>()
        policy.request(proxy) { starts += now; "ok" }
        cancel = true
        try { policy.request(proxy) { fail("No request after cancelled pacing") }; fail("Expected cancellation") }
        catch (_: CancellationException) { }
        cancel = false
        policy.request(proxy) { starts += now; "ok" }
        assertEquals(listOf(0L, 2_000L), starts)
        assertEquals(listOf(2_000L), waits)
    }

    @Test fun anExtremeRetryHeaderCannotOverflowIntoAnImmediateRetry() = runBlocking {
        var now = 1L
        val policy = AniListRequestPolicy(clock = { now }, spacingMillis = 0)
        var calls = 0
        repeat(2) {
            try { policy.request(upstream) { calls++; throw failure(it, 429, Long.MAX_VALUE) } }
            catch (error: AniWaveRequestException) { assertTrue(error.failure.retrySeconds!! > 0) }
            now++
        }
        assertEquals(1, calls)
    }

    @Test fun aRateLimitReceivedOnTheTransportMirrorAlsoAppliesToItsExplicitUrl() = runBlocking {
        val mirror = "https://aniwave.bz/api/anilist"
        val policy = AniListRequestPolicy(clock = { 0L }, spacingMillis = 0)
        val calls = mutableListOf<String>()
        suspend fun fetch(url: String): String {
            calls += url
            if (url != upstream) throw failure(mirror, 429, 120)
            return "ok"
        }
        assertEquals("ok", policy.request(proxy, ::fetch))
        assertEquals("ok", policy.request(mirror, ::fetch))
        assertEquals(listOf(proxy, upstream, upstream), calls)
    }
}

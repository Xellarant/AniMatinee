// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class AniWaveMirrorTransportTest {
    private val primary = "https://aniwave.cx/api-proxy/info/21?source=anilist"
    private val mirror = "https://aniwave.bz/api-proxy/info/21?source=anilist"

    @Test fun canonicalCatalogRequestsPreferTheWorkingMirror() = runBlocking {
        val requested = mutableListOf<String>()
        assertEquals("catalog", withAniWaveMirror(primary) { requested += it; "catalog" })
        assertEquals(listOf(mirror), requested)
    }

    @Test fun homePagesAndPlayerStartOnTheSameVerifiedOrigin() = runBlocking {
        for (path in listOf("/api/home-widget?tab=updated-dub&page=2", "/api/anilist", "/api/p")) {
            val calls = mutableListOf<String>()
            withAniWaveMirror("https://aniwave.cx$path") { calls += it }
            assertEquals(listOf("https://aniwave.bz$path"), calls)
        }
    }

    @Test fun transportFailureUsesOneKnownMirrorAndPreservesPathAndQuery() = runBlocking {
        for (problem in listOf(AniWaveProblem.DNS, AniWaveProblem.CONNECTION, AniWaveProblem.TIMEOUT)) {
            val requested = mutableListOf<String>()
            val response = withAniWaveMirror(primary) { url ->
                requested += url
                if (url == mirror) throw AniWaveRequestException(AniWaveFailure.at(AniWaveStage.CATALOG, url, problem))
                "catalog"
            }
            assertEquals("catalog", response)
            assertEquals(listOf(mirror, primary), requested)
        }
    }

    @Test fun httpTlsInvalidAndUnavailableResponsesAreNotRetried() {
        for (problem in listOf(AniWaveProblem.HTTP, AniWaveProblem.TLS, AniWaveProblem.INVALID, AniWaveProblem.UNAVAILABLE)) {
            val expected = AniWaveRequestException(AniWaveFailure.at(AniWaveStage.PLAYER, mirror, problem, if (problem == AniWaveProblem.HTTP) 403 else null))
            var calls = 0
            val actual = assertThrows(AniWaveRequestException::class.java) {
                runBlocking { withAniWaveMirror(primary) { calls++; throw expected } }
            }
            assertSame(expected, actual)
            assertEquals(1, calls)
        }
    }

    @Test fun unrelatedHostsInsecureUrlsAndCredentialsDoNotSelectAMirror() {
        for (url in listOf(
            "https://aniwaves.stream/api/p", "https://strm.cx/stream/anilist/21/1/sub",
            "https://aniwave.bz/api/p", "http://aniwave.cx/api/p", "https://aniwave.cx:444/api/p",
            "https://user@aniwave.cx/api/p",
        )) {
            var calls = 0
            assertThrows(AniWaveRequestException::class.java) {
                runBlocking { withAniWaveMirror(url) {
                    calls++
                    throw AniWaveRequestException(AniWaveFailure.at(AniWaveStage.PLAYER, url, AniWaveProblem.CONNECTION))
                } }
            }
            assertEquals(1, calls)
        }
    }

    @Test fun aFallbackFailureIsReportedWithoutRecursionOrStaleMirrorError() {
        val requested = mutableListOf<String>()
        val actual = assertThrows(AniWaveRequestException::class.java) {
            runBlocking { withAniWaveMirror(primary) { url ->
                requested += url
                throw AniWaveRequestException(AniWaveFailure.at(AniWaveStage.WATCH, url, AniWaveProblem.CONNECTION))
            } }
        }
        assertEquals(listOf(mirror, primary), requested)
        assertEquals("aniwave.cx", actual.failure.host)
    }

    @Test fun cancellationDoesNotStartAMirrorRequest() {
        var calls = 0
        assertThrows(CancellationException::class.java) {
            runBlocking { withAniWaveMirror(primary) { calls++; throw CancellationException("closed") } }
        }
        assertEquals(1, calls)
    }

    @Test fun aRateLimitedAnilistProxyUsesOneDirectUpstreamRequest() = runBlocking {
        val proxy = "https://aniwave.cx/api/anilist"
        val calls = mutableListOf<String>()
        val result = withAniListFallback(proxy) { url ->
            calls += url
            if (url == proxy) throw AniWaveRequestException(AniWaveFailure.at(AniWaveStage.CATALOG, url, AniWaveProblem.HTTP, 429))
            "metadata"
        }
        assertEquals("metadata", result)
        assertEquals(listOf(proxy, "https://graphql.anilist.co"), calls)
    }

    @Test fun anilistFallbackDoesNotRetryAccessErrorsOrUnrelatedEndpoints() {
        for ((url, problem, status) in listOf(
            Triple("https://aniwave.cx/api/anilist", AniWaveProblem.HTTP, 403),
            Triple("https://aniwave.cx/api/anilist", AniWaveProblem.TLS, null),
            Triple("https://aniwave.cx/api/p", AniWaveProblem.HTTP, 429),
            Triple("https://graphql.anilist.co", AniWaveProblem.HTTP, 429),
        )) {
            var calls = 0
            assertThrows(AniWaveRequestException::class.java) {
                runBlocking { withAniListFallback(url) {
                    calls++
                    throw AniWaveRequestException(AniWaveFailure.at(AniWaveStage.CATALOG, url, problem, status))
                } }
            }
            assertEquals(1, calls)
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import okhttp3.ResponseBody.Companion.asResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWavePlaylistRetryTest {
    private val master = Request.Builder().url("https://cdn.test/watch/master.m3u8?sig=A%2BB&n=2")
        .header("Origin", "https://strm.cx").header("Referer", "https://strm.cx/")
        .header("User-Agent", "Player").build()
    private val variant = master.newBuilder().url("https://cdn.test/watch/720.M3U8?sig=abc").build()

    private fun interceptor(
        url: String = master.url.toString(), origin: String = "https://strm.cx",
        ref: String = "$origin/", type: ExtractorLinkType = ExtractorLinkType.M3U8,
    ) = runBlocking {
        AniWaveProvider().getVideoInterceptor(newExtractorLink("AniWave", "Test", url, type) {
            headers = mapOf("Origin" to origin)
            referer = ref
        })
    }

    private fun reply(request: Request, code: Int) = Response.Builder().request(request)
        .protocol(Protocol.HTTP_1_1).code(code).message("Fixture").body("status $code".toResponseBody())

    private fun client(retry: Interceptor, server: Interceptor) =
        OkHttpClient.Builder().addInterceptor(retry).addInterceptor(server).build()

    @Test fun onlyStrmHlsLinksOptIn() {
        assertNotNull(interceptor())
        assertNull(interceptor(origin = "https://vidcloud.co"))
        assertNull(interceptor(origin = "https://strm.cx.invalid"))
        assertNull(interceptor(ref = "https://aniwave.cx/"))
        assertNull(interceptor(type = ExtractorLinkType.VIDEO))
        for (url in listOf("http://cdn.test/a.m3u8", "https://user@cdn.test/a.m3u8",
            "https://cdn.test:8443/a.m3u8", "https://cdn.test/movie.mp4", "https://cdn.test/a.m3u8#x")) {
            assertNull(interceptor(url))
        }
    }

    @Test fun masterAndVariantRecoverOnceWithTheExactSignedRequest() {
        val seen = mutableListOf<Request>()
        var closed = 0
        val client = client(checkNotNull(interceptor())) { chain ->
            val req = chain.request()
            seen += req
            if (seen.size % 2 == 1) {
                val source = object : ForwardingSource(Buffer()) {
                    override fun close() {
                        closed++
                        super.close()
                    }
                }
                reply(req, if (req == master) 502 else 504).body(source.buffer().asResponseBody()).build()
            } else {
                assertEquals(seen.size / 2, closed)
                reply(req, 200).build()
            }
        }
        for (request in listOf(master, variant)) {
            client.newCall(request).execute().use { assertEquals("status 200", it.body.string()) }
            assertSame(request, seen.last())
            assertSame(request, seen[seen.lastIndex - 1])
        }
        assertEquals(4, seen.size)
    }

    @Test fun persistentErrorsStayReadableAndPlayerReloadsDoNotMultiplyRetries() {
        var pauses = 0
        var calls = 0
        val client = client(AniWavePlaylistRetry(master.url) { pauses++ }) {
            calls++
            reply(it.request(), if (calls == 1) 502 else 504).build()
        }
        val other = variant.newBuilder().url("https://cdn.test/480.m3u8").build()
        for (request in listOf(master, master, variant, other)) {
            client.newCall(request).execute().use {
                assertEquals(504, it.code)
                assertEquals("status 504", it.body.string())
            }
        }
        assertEquals(2, pauses)
        assertEquals(6, calls)
    }

    @Test fun noReplayForMediaKeysCaptionsRangesOtherOriginsOrNonGetRequests() {
        val excluded = listOf("https://cdn.test/a.ts?x=.m3u8", "https://cdn.test/a.key",
            "https://cdn.test/en.vtt", "https://other.test/a.m3u8", "http://cdn.test/a.m3u8",
            "https://cdn.test:444/a.m3u8", "https://a:b@cdn.test/a.m3u8").map {
            master.newBuilder().url(it).build()
        } + listOf(master.newBuilder().header("Range", "bytes=0-1023").build(),
            master.newBuilder().head().build(), master.newBuilder().post("data".toRequestBody()).build())
        val client = client(AniWavePlaylistRetry(master.url) { error("Replay") }) { reply(it.request(), 502).build() }
        for (request in excluded) {
            client.newCall(request).execute().use { assertEquals("status 502", it.body.string()) }
        }
    }

    @Test fun successDenialThrottleRedirectAndCacheResponsesPassThrough() {
        fun checkResponse(response: Response) {
            val client = client(AniWavePlaylistRetry(master.url) { error("Replay") }) { response }
            client.newCall(master).execute().use { assertEquals("status ${response.code}", it.body.string()) }
        }
        for (code in listOf(200, 401, 403, 404, 410, 429, 500, 503)) checkResponse(reply(master, code).build())
        for (header in listOf("Retry-After", "RateLimit-Reset", "X-RateLimit-Reset", "cf-mitigated")) {
            checkResponse(reply(master, 502).header(header, "30").build())
        }
        checkResponse(reply(master, 502).priorResponse(reply(master, 302).build()).build())
        checkResponse(reply(master, 502).cacheResponse(reply(master, 502).build()).build())
        checkResponse(reply(variant, 504).build())
    }

    @Test fun cancellationOrInterruptionDuringBackoffStopsTheSecondRequest() {
        var calls = 0
        lateinit var call: okhttp3.Call
        fun exercise(pause: () -> Unit) {
            val client = client(AniWavePlaylistRetry(master.url, pause)) {
                calls++
                reply(it.request(), 502).build()
            }
            call = client.newCall(master)
            assertThrows(IOException::class.java) { call.execute().close() }
        }
        exercise { call.cancel() }
        try {
            exercise { throw InterruptedException() }
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
        assertEquals(2, calls)
    }

    @Test fun ioFailuresPropagateWithoutReplay() {
        val failure = InterruptedIOException("Timed out")
        val client = client(AniWavePlaylistRetry(master.url) { error("Replay") }) { throw failure }
        assertSame(failure, assertThrows(IOException::class.java) { client.newCall(master).execute() })
    }
}

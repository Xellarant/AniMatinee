// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.extractorApis
import com.lagradost.cloudstream3.utils.newExtractorLink
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveStreamPlaybackTest {
    private val episode = AniWaveStreamEpisode(
        "https://aniwaves.stream/watch/example-1/ep-1",
        1,
        "Episode 1",
        listOf(
            AniWaveStreamServer("https://ntwwju5fb.org/e/abc", "BYFMS", false),
            AniWaveStreamServer("https://playmogo.com/e/def", "DGHG", false),
            AniWaveStreamServer("https://mfw09.org/e/ghi", "MGCLD", false),
        ),
    )

    @Test
    fun byfmsAliasUsesThePublishedByseExtractorForItsAdvertisedOrigin() = runBlocking {
        val calls = mutableListOf<String>()
        val byse = object : ExtractorApi() {
            override val mainUrl = "https://ntwwju5fb.org"
            override val name = "Byse"
            override val requiresReferer = true
            override suspend fun getUrl(
                url: String,
                referer: String?,
                subtitleCallback: (SubtitleFile) -> Unit,
                callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit,
            ) {
                calls += url
                callback(newExtractorLink(name, name, "https://cdn.test/byse.m3u8", ExtractorLinkType.M3U8))
            }
        }
        val result = AniWaveStreamPlayback(
            apis = emptyList(),
            byseAlias = { origin ->
                assertEquals("https://ntwwju5fb.org", origin)
                byse
            },
        ).resolve(episode.copy(servers = listOf(episode.servers.first())))

        assertEquals(listOf("https://ntwwju5fb.org/e/abc"), calls)
        assertEquals(listOf("https://cdn.test/byse.m3u8"), result.streams.map { it.url })
        assertTrue(result.streams.single().hls)
        assertTrue(result.failures.isEmpty())
    }

    @Test
    fun reportsTlsFailuresWithoutExposingExtractorExceptionText() = runBlocking {
        val tls = object : ExtractorApi() {
            override val mainUrl = "https://playmogo.com"
            override val name = "DGHG"
            override val requiresReferer = true
            override suspend fun getUrl(
                url: String,
                referer: String?,
                subtitleCallback: (SubtitleFile) -> Unit,
                callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit,
            ) {
                throw SSLHandshakeException("certificate detail and token=private-value")
            }
        }
        val result = AniWaveStreamPlayback(listOf(tls))
            .resolve(episode.copy(servers = listOf(episode.servers[1])))

        assertEquals(AniWaveProblem.TLS, result.failures.single().problem)
        assertTrue(result.failures.single().message.contains("playmogo.com"))
        assertTrue(!result.failures.single().message.contains("private-value"))
    }

    @Test
    fun allAdvertisedServersProduceDirectHlsAndSubtitleFixtures() = runBlocking {
        val calls = mutableListOf<String>()
        val ntww = object : ExtractorApi() {
            override val mainUrl = "https://ntwwju5fb.org"
            override val name = "BYFMS"
            override val requiresReferer = true
            override suspend fun getUrl(
                url: String,
                referer: String?,
                subtitleCallback: (SubtitleFile) -> Unit,
                callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit,
            ) {
                calls += url
                // A dead first server exercises fallback to the next advertised player.
            }
        }
        val playmogo = object : ExtractorApi() {
            override val mainUrl = "HTTPS://PLAYMOGO.COM:443/"
            override val name = "DGHG"
            override val requiresReferer = true
            override suspend fun getUrl(
                url: String,
                referer: String?,
                subtitleCallback: (SubtitleFile) -> Unit,
                callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit,
            ) {
                calls += url
                callback(newExtractorLink(name, name, "https://cdn.test/video.mp4", ExtractorLinkType.VIDEO) {
                    this.referer = "http://invalid.test/frame"
                    headers = mapOf("X-Fixture" to "direct")
                })
                callback(newExtractorLink(name, name, "https://cdn.test/ignored.mpd", ExtractorLinkType.DASH))
                // Invalid media and subtitle URLs must never escape the resolver.
                callback(newExtractorLink(name, name, "http://cdn.test/ignored.mp4", ExtractorLinkType.VIDEO))
            }
        }
        val mfw = object : ExtractorApi() {
            override val mainUrl = "https://mfw09.org"
            override val name = "MGCLD"
            override val requiresReferer = true
            override suspend fun getUrl(
                url: String,
                referer: String?,
                subtitleCallback: (SubtitleFile) -> Unit,
                callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit,
            ) {
                calls += url
                callback(newExtractorLink(name, name, "https://cdn.test/mfw.m3u8", ExtractorLinkType.M3U8) {
                    this.referer = "https://mfw09.org/"
                })
                subtitleCallback(newSubtitleFile("English", "https://cdn.test/english.vtt") {
                    headers = mapOf("X-Fixture" to "captions")
                })
                subtitleCallback(newSubtitleFile("Ignored", "http://cdn.test/ignored.vtt"))
            }
        }
        val result = AniWaveStreamPlayback(listOf(ntww, playmogo, mfw)).resolve(episode)

        assertEquals(
            listOf(
                "https://ntwwju5fb.org/e/abc",
                "https://playmogo.com/e/def",
                "https://mfw09.org/e/ghi",
            ),
            calls,
        )
        assertEquals(
            setOf("https://cdn.test/video.mp4", "https://cdn.test/mfw.m3u8"),
            result.streams.map { it.url }.toSet(),
        )
        assertTrue(result.streams.single { it.url.endsWith(".mp4") }.hls.not())
        assertTrue(result.streams.single { it.url.endsWith(".m3u8") }.hls)
        assertEquals("https://playmogo.com", result.streams.single { it.url.endsWith(".mp4") }.referer)
        assertEquals("DGHG · Subbed", result.streams.single { it.url.endsWith(".mp4") }.server)
        assertEquals("MGCLD · Subbed", result.streams.single { it.url.endsWith(".m3u8") }.server)
        assertEquals(listOf("https://cdn.test/english.vtt"), result.subtitles.map { it.url })
        assertEquals("English", result.subtitles.single().language)
        assertEquals(mapOf("X-Fixture" to "captions"), result.subtitles.single().headers)
        assertEquals(AniWaveProblem.NO_SOURCES, result.failures.first().problem)
    }

    @Test
    fun providerEmitsStreamLinkTypesAndSubtitlesFromMultipleServers() = runBlocking {
        val calls = mutableListOf<String>()
        val apis = listOf(
            object : ExtractorApi() {
                override val mainUrl = "https://ntwwju5fb.org"
                override val name = "BYFMS"
                override val requiresReferer = true
                override suspend fun getUrl(
                    url: String,
                    referer: String?,
                    subtitleCallback: (SubtitleFile) -> Unit,
                    callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit,
                ) {
                    calls += url
                }
            },
            object : ExtractorApi() {
                override val mainUrl = "https://playmogo.com"
                override val name = "DGHG"
                override val requiresReferer = true
                override suspend fun getUrl(
                    url: String,
                    referer: String?,
                    subtitleCallback: (SubtitleFile) -> Unit,
                    callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit,
                ) {
                    calls += url
                    callback(newExtractorLink(name, name, "https://cdn.test/provider.mp4", ExtractorLinkType.VIDEO))
                }
            },
            object : ExtractorApi() {
                override val mainUrl = "https://mfw09.org"
                override val name = "MGCLD"
                override val requiresReferer = true
                override suspend fun getUrl(
                    url: String,
                    referer: String?,
                    subtitleCallback: (SubtitleFile) -> Unit,
                    callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit,
                ) {
                    calls += url
                    callback(newExtractorLink(name, name, "https://cdn.test/provider.m3u8", ExtractorLinkType.M3U8))
                    subtitleCallback(newSubtitleFile("English", "https://cdn.test/provider.vtt"))
                }
            },
        )
        val watchPage = """
            <div id="watch-page" data-id="1" data-slug="example-1">
              <div id="w-info"><h1 class="title d-title">Example</h1>
                <div class="bmeta"><div class="meta">
                  <div>Type: <span>TV</span></div><div>Premiered: <span>2024</span></div>
                </div></div>
              </div>
              <div id="w-episodes"><a href="/watch/example-1/ep-1" data-num="1">1</a></div>
              <div id="w-servers">
                <li data-url="https://ntwwju5fb.org/e/abc" data-type="sub">BYFMS</li>
                <li data-url="https://playmogo.com/e/def" data-type="sub">DGHG</li>
                <li data-url="https://mfw09.org/e/ghi" data-type="sub">MGCLD</li>
              </div>
            </div>
        """.trimIndent()
        extractorApis.addAll(apis)
        try {
            val provider = AniWaveProvider(
                get = { watchPage },
                postJson = { _, _ -> error("AniWave.cx must not be queried for native stream playback") },
            )
            val links = mutableListOf<com.lagradost.cloudstream3.utils.ExtractorLink>()
            val subtitles = mutableListOf<SubtitleFile>()
            assertTrue(provider.loadLinks(
                "https://aniwaves.stream/watch/example-1/ep-1",
                false,
                subtitles::add,
                links::add,
            ))
            assertEquals(
                setOf(ExtractorLinkType.VIDEO, ExtractorLinkType.M3U8),
                links.map { it.type }.toSet(),
            )
            assertEquals(setOf("https://cdn.test/provider.mp4", "https://cdn.test/provider.m3u8"), links.map { it.url }.toSet())
            assertEquals(listOf("https://cdn.test/provider.vtt"), subtitles.map { it.url })
            assertEquals(
                listOf(
                    "https://ntwwju5fb.org/e/abc",
                    "https://playmogo.com/e/def",
                    "https://mfw09.org/e/ghi",
                ),
                calls,
            )
        } finally {
            apis.forEach(extractorApis::remove)
        }
    }

    @Test
    fun editionBookmarksResolveTheirNativeStreamServersBeforeCrossCatalogFallback() = runBlocking {
        val playerCalls = mutableListOf<String>()
        val watchRequests = mutableListOf<String>()
        var crossCatalogRequests = 0

        fun player(
            origin: String,
            playerName: String,
            mediaUrl: String,
            type: ExtractorLinkType,
        ): ExtractorApi = object : ExtractorApi() {
            override val mainUrl = origin
            override val name = playerName
            override val requiresReferer = true
            override suspend fun getUrl(
                url: String,
                referer: String?,
                subtitleCallback: (SubtitleFile) -> Unit,
                callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit,
            ) {
                playerCalls += url
                callback(newExtractorLink(name, name, mediaUrl, type))
            }
        }

        val apis = listOf(
            player(
                "https://playmogo.com",
                "DGHG",
                "https://cdn.test/native-sub.mp4",
                ExtractorLinkType.VIDEO,
            ),
            player(
                "https://mfw09.org",
                "MGCLD",
                "https://cdn.test/native-dub.m3u8",
                ExtractorLinkType.M3U8,
            ),
        )
        val watchPage = """
            <div id="watch-page" data-id="7" data-slug="example-7">
              <div id="w-info"><h1 class="title d-title">Example</h1>
                <div class="bmeta"><div class="meta"><div>Type: <span>TV</span></div></div></div>
              </div>
              <div id="w-episodes"><a href="/watch/example-7/ep-1" data-num="1">1</a></div>
              <div id="w-servers">
                <li data-url="https://playmogo.com/e/native-sub" data-type="sub">DGHG</li>
                <li data-url="https://mfw09.org/e/native-dub" data-type="dub">MGCLD</li>
              </div>
            </div>
        """.trimIndent()
        data class EditionCase(
            val edition: String,
            val status: DubStatus,
            val frame: String,
            val mediaUrl: String,
            val mediaType: ExtractorLinkType,
        )
        val cases = listOf(
            EditionCase(
                "sub",
                DubStatus.Subbed,
                "https://playmogo.com/e/native-sub",
                "https://cdn.test/native-sub.mp4",
                ExtractorLinkType.VIDEO,
            ),
            EditionCase(
                "dub",
                DubStatus.Dubbed,
                "https://mfw09.org/e/native-dub",
                "https://cdn.test/native-dub.m3u8",
                ExtractorLinkType.M3U8,
            ),
        )

        extractorApis.addAll(apis)
        try {
            val provider = AniWaveProvider(
                get = { url ->
                    watchRequests += url
                    watchPage
                },
                postJson = { _, _ ->
                    crossCatalogRequests++
                    error("Native stream edition playback must not require an AniWave.cx match")
                },
            )

            for (case in cases) {
                val loaded = provider.load("https://aniwaves.stream/watch/example-7#${case.edition}") as AnimeLoadResponse
                val episode = loaded.episodes.getValue(case.status).single()
                assertEquals("https://aniwaves.stream/watch/example-7/ep-1#${case.edition}", episode.data)

                val links = mutableListOf<com.lagradost.cloudstream3.utils.ExtractorLink>()
                assertTrue(provider.loadLinks(episode.data, false, {}, links::add))
                assertEquals(case.mediaUrl, links.single().url)
                assertEquals(case.mediaType, links.single().type)
                assertEquals(case.frame, playerCalls.last())
            }

            assertTrue(watchRequests.all { it.startsWith("https://aniwaves.stream/") })
            // Native playback must not require the cross-catalog player. The
            // first title load may make one optional metadata lookup; the
            // short-lived negative cache prevents the second edition from
            // repeating it.
            assertEquals(1, crossCatalogRequests)
            assertEquals(
                listOf(
                    "https://playmogo.com/e/native-sub",
                    "https://mfw09.org/e/native-dub",
                ),
                playerCalls,
            )
        } finally {
            apis.forEach(extractorApis::remove)
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.extractorApis
import com.lagradost.cloudstream3.utils.newExtractorLink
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
    fun exactStreamHostsAreDelegatedInAdvertisedOrderIncludingMfw09() = runBlocking {
        val calls = mutableListOf<String>()
        val api = object : ExtractorApi() {
            override val mainUrl = "https://playmogo.com"
            override val name = "PlayMogo"
            override val requiresReferer = true
            override suspend fun getUrl(
                url: String,
                referer: String?,
                subtitleCallback: (SubtitleFile) -> Unit,
                callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit,
            ) {
                calls += url
                callback(newExtractorLink(name, name, "https://cdn.test/video.m3u8", ExtractorLinkType.M3U8))
            }
        }
        val ntww = object : ExtractorApi() {
            override val mainUrl = "https://ntwwju5fb.org"
            override val name = "NTW"
            override val requiresReferer = true
            override suspend fun getUrl(
                url: String,
                referer: String?,
                subtitleCallback: (SubtitleFile) -> Unit,
                callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit,
            ) {
                calls += url
                // Simulate a dead first server: no callback means playback tries the next one.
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
                callback(newExtractorLink(name, name, "https://cdn.test/mfw.m3u8", ExtractorLinkType.M3U8))
            }
        }
        extractorApis.add(ntww)
        extractorApis.add(api)
        try {
            val result = AniWaveStreamPlayback(listOf(ntww, api)).resolve(episode)
            assertEquals(listOf("https://ntwwju5fb.org/e/abc", "https://playmogo.com/e/def"), calls)
            assertEquals("https://cdn.test/video.m3u8", result.streams.single().url)
            val mfwResult = AniWaveStreamPlayback(listOf(mfw)).resolve(episode.copy(servers = episode.servers.takeLast(1)))
            assertEquals("https://cdn.test/mfw.m3u8", mfwResult.streams.single().url)
        } finally {
            extractorApis.remove(ntww)
            extractorApis.remove(api)
        }
    }
}

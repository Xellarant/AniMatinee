// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveDarkSummonerTest {
    private val title = "I’m Dating a Dark Summoner"
    private val series = "https://aniwave.si/series/im-dating-a-dark-summoner/"
    private val info = "https://aniwave.cx/api-proxy/info/208025?source=anilist"
    private fun watch(number: Int) = "https://aniwave.si/im-dating-a-dark-summoner-episode-$number-english-subbed/"
    private val listing = """
        <div class="postbody"><div class="bigcontent"><div class="infox"><h1 class="entry-title">$title</h1>
        <div class="spe"><span><b>Released:</b> 2026</span><span><b>Type:</b> Anime</span></div></div></div>
        <div class="eplister"><ul>${listOf(4, 3).joinToString("") { n ->
            """<li><a href="${watch(n)}"><div class="epl-num">$n</div><div class="epl-title">$title Episode $n English Subbed</div></a></li>"""
        }}</ul></div></div>
    """.trimIndent()
    private val detail = """{"status":"success","data":{"id":208025,"title":{"english":"I`m Dating a Dark Summoner"},
        "format":"TV","year":null,"episodes":[{"episodeNumber":3,"title":"Three","airDate":"2026-10-19"},
        {"episodeNumber":1,"airDate":"2026-10-05"},{"episodeNumber":4,"title":"Four","airDate":"2026-10-26"}]}}"""

    @Test fun adjacentEpisodesUseTheirOwnSubbedPlayerAfterAColdStartWithNoSearchOrLegacyMedia() = runBlocking {
        val provider = AniWaveProvider({ url ->
            when (url) {
                series -> listing
                info -> detail
                else -> error("Unexpected catalog URL $url")
            }
        }, { _, _ -> error("The verified catalog identity should work during a search outage") })
        val response = provider.load(series) as AnimeLoadResponse
        val episodes = response.episodes.getValue(DubStatus.Subbed)
        assertEquals(listOf(3, 4), episodes.map { it.episode })

        val requested = mutableListOf<Int>()
        val cold = AniWaveProvider({ throw IOException("Legacy media unavailable") },
            { _, _ -> error("A saved episode should not search") }) { id, number, dub, _, _ ->
            assertEquals(208025, id)
            assertFalse(dub)
            requested += number
            AniWaveCxOptions(listOf(AniWaveCxStream("https://media.test/$number.m3u8", "Fixture", "Auto")))
        }
        val links = mutableListOf<String>()
        for (episode in episodes) {
            assertTrue(episode.data.startsWith("${watch(requireNotNull(episode.episode))}#aniwave-sub="))
            assertTrue(cold.loadLinks(episode.data, false, {}, { links += it.url }))
        }
        assertEquals(listOf(3, 4), requested)
        assertEquals(listOf("https://media.test/3.m3u8", "https://media.test/4.m3u8"), links)
    }

    @Test fun contradictoryAndUnconfirmedCatalogIdentitiesLeaveTheOriginalBookmarksUsable() = runBlocking {
        val invalid = listOf(
            detail.replace("208025", "208026"),
            detail.replace("I`m Dating a Dark Summoner", "A Different Show"),
            detail.replace("\"TV\"", "\"MOVIE\""),
            detail.replace("\"year\":null", "\"year\":2025"),
            detail.replace("2026-10-05", "2025-10-05"),
            detail.replace(",\"airDate\":\"2026-10-05\"", ""),
        )
        for (alternate in invalid) {
            val provider = AniWaveProvider({ url -> if (url == series) listing else alternate },
                { _, _ -> throw IOException("Search rate-limited") })
            val response = provider.load(series) as AnimeLoadResponse
            assertEquals(listOf(watch(3), watch(4)), response.episodes.getValue(DubStatus.Subbed).map { it.data })
        }
    }

    @Test fun theVerifiedPlayerIsLimitedToThePublishedSubbedTitleAndReleaseYear() = runBlocking {
        for ((url, html) in listOf(
            series.replace("im-dating", "another-release") to listing,
            series to listing.replace(title, "Another Show"),
            series to listing.replace("English Subbed", "English Dubbed"),
            series to listing.replace("2026", "2025"),
        )) {
            val fetched = mutableListOf<String>()
            val provider = AniWaveProvider({ requested ->
                fetched += requested
                if (requested == url) html else detail
            }, { _, _ -> throw IOException("Search rate-limited") })
            val response = provider.load(url) as AnimeLoadResponse
            assertEquals(listOf(url), fetched)
            assertEquals(listOf(watch(3), watch(4)), response.episodes.values.flatten().map { it.data })
        }
    }
}

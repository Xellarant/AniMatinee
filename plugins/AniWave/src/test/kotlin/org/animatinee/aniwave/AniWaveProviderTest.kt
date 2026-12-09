// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class AniWaveProviderTest {
    private val titleUrl = "https://aniwave.si/series/example/"
    private val episodeUrl = "https://aniwave.si/example-episode-1-english-subbed/"
    private val poster = "https://aniwave.si/wp-content/uploads/2024/05/example.jpg"

    private fun titlePage(kind: String) = """
        <div class="postbody">
        <div class="bixbox animefull"><div class="bigcontent nobigcv">
          <div class="thumbook"><div class="thumb"><img src="$poster"></div></div>
          <div class="infox"><h1 class="entry-title" itemprop="name">Example</h1>
            <div class="info-content"><div class="spe">
              <span><b>Released:</b> 2024</span><span><b>Duration:</b> 24 min.</span>
              <span><b>Type:</b> $kind</span></div>
              <div class="genxed"><a>Adventure</a></div></div></div>
        </div></div>
        <div class="bixbox synp"><div class="entry-content" itemprop="description"><p>Example synopsis.</p></div></div>
        <div class="bixbox bxcl epcheck"><div class="eplister"><ul><li data-index="0">
          <a href="$episodeUrl"><div class="epl-num">1</div>
          <div class="epl-title">Example Episode 1 English Subbed</div></a>
        </li></ul></div></div>
        </div>
    """.trimIndent()

    @Test
    fun animeDetailsExposePreviewsAndTheEpisodePageAsThePlaybackBookmark() = runBlocking {
        val provider = AniWaveProvider { url ->
            assertEquals(titleUrl, url)
            titlePage("Anime")
        }
        val detail = provider.load(titleUrl) as AnimeLoadResponse
        assertEquals(TvType.Anime, detail.type)
        assertEquals(poster, detail.posterUrl)
        assertEquals("Example synopsis.", detail.plot)
        assertEquals(2024, detail.year)
        assertEquals(24, detail.duration)
        val episode = detail.episodes.getValue(DubStatus.Subbed).single()
        assertEquals(1, episode.episode)
        assertEquals(poster, episode.posterUrl)
        assertEquals(episodeUrl, episode.data)
    }

    @Test
    fun moviesPlayTheirEpisodePageAndUnsupportedPlayersReportAnError() {
        val provider = AniWaveProvider { url ->
            when (url) {
                titleUrl -> titlePage("Movie")
                episodeUrl -> """<div id="pembed"><iframe src="https://unsupported.example/embed"></iframe></div>"""
                else -> error("Unexpected request")
            }
        }
        runBlocking {
            val detail = provider.load(titleUrl) as MovieLoadResponse
            assertEquals(TvType.AnimeMovie, detail.type)
            assertEquals(episodeUrl, detail.dataUrl)
            assertFalse(detail.comingSoon)
        }
        assertThrows(ErrorLoadingException::class.java) {
            runBlocking {
                provider.loadLinks(episodeUrl, false, { error("Unexpected subtitle") }, { error("Unexpected link") })
            }
        }
    }
}

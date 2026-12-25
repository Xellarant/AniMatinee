package org.animatinee.aniwave

import kotlinx.coroutines.runBlocking
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveStreamCatalogTest {
    private val home = """
        <div id="list-items"><div class="item">
          <div class="ani poster"><a href="/watch/one-piece-81553">
            <img src="https://qqqcdn.cloud/ani/81553.jpg">
            <div class="meta"><div class="right">TV</div></div>
          </a></div><div class="info"><a class="name d-title" href="/watch/one-piece-81553">One Piece</a></div>
        </div></div>
    """.trimIndent()

    private val title = """
        <div id="watch-page" data-id="81553" data-slug="one-piece-81553">
          <div id="w-info"><h1 class="title d-title">One Piece</h1>
            <img src="https://qqqcdn.cloud/ani/81553.jpg">
            <div class="bmeta"><div class="meta">
              <div>Type: <span>TV</span></div><div>Premiered: <span>1999</span></div>
            </div></div>
          </div>
          <div id="w-episodes"><a href="/watch/one-piece-81553/ep-1" data-num="1">1</a></div>
          <div id="w-servers">
            <li data-url="https://ntwwju5fb.org/e/rxu8x08r9ru7" data-type="sub">BYFMS</li>
            <li data-url="https://playmogo.com/e/jim37ttxr5jp" data-type="sub">DGHG</li>
          </div>
        </div>
    """.trimIndent()

    @Test
    fun listingPreservesStreamIdentityAndPoster() = runBlocking {
        val catalog = AniWaveStreamCatalog { home }
        val (cards, next) = catalog.home(1)
        assertEquals(false, next)
        assertEquals(1, cards.size)
        assertEquals("https://aniwaves.stream/watch/one-piece-81553", cards.single().url)
        assertEquals("https://qqqcdn.cloud/ani/81553.jpg", cards.single().poster)
        assertEquals(AniWaveKind.ANIME, cards.single().kind)
    }

    @Test
    fun detailKeepsStreamEpisodeAndAdvertisedServers() = runBlocking {
        val catalog = AniWaveStreamCatalog { title }
        val detail = catalog.fullDetail(requireNotNull(streamWatch("https://aniwaves.stream/watch/one-piece-81553")))
        requireNotNull(detail)
        assertEquals("One Piece", detail.card.title)
        assertEquals(1999, detail.year)
        assertEquals(listOf(1), detail.episodes.map { it.number })
        assertEquals(
            listOf("ntwwju5fb.org", "playmogo.com"),
            detail.episodes.single().servers.map { java.net.URI(it.url).host },
        )
        assertTrue(detail.episodes.single().servers.all { it.dubbed == false })
    }

    @Test
    fun searchUsesThePublicSearchEndpoint() = runBlocking {
        val catalog = AniWaveStreamCatalog { url ->
            assertEquals("https://aniwaves.stream/search?keyword=One%20Piece", url)
            home
        }
        assertEquals("One Piece", catalog.search("One Piece").single().title)
    }

    @Test
    fun providerLoadsNativeStreamEpisodesWithoutCrossCatalogIdMatching() = runBlocking {
        val provider = AniWaveProvider(
            get = { title },
            postJson = { _, _ -> error("AniWave.cx must not be queried for native stream metadata") },
        )
        val loaded = provider.load("https://aniwaves.stream/watch/one-piece-81553") as AnimeLoadResponse
        val episode = loaded.episodes.getValue(DubStatus.None).single()
        assertEquals("https://aniwaves.stream/watch/one-piece-81553/ep-1", episode.data)
        assertEquals(1, episode.episode)
    }
}

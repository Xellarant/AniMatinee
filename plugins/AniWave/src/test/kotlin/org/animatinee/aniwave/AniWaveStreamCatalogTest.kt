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
            <li data-url="https://mfw09.org/e/english-dub" data-type="dub">MGCLD</li>
            <li data-url="https://mfw09.org/e/english-dub" data-type="dub">MGCLD duplicate</li>
          </div>
        </div>
    """.trimIndent()

    private val episodeTwo = title
        .replace(
            """data-id="81553" data-slug="one-piece-81553">""",
            """data-id="81553" data-slug="one-piece-81553" data-ep="2">""",
        )
        .replace(
            """<a href="/watch/one-piece-81553/ep-1" data-num="1">1</a>""",
            """<a href="/watch/one-piece-81553/ep-1" data-num="1">1</a>
            <a href="/watch/one-piece-81553/ep-2" data-num="2">2</a>""",
        )
        .replace("https://ntwwju5fb.org/e/rxu8x08r9ru7", "https://ntwwju5fb.org/e/episode-two-sub")
        .replace("https://playmogo.com/e/jim37ttxr5jp", "https://playmogo.com/e/episode-two-sub")
        .replace("https://mfw09.org/e/english-dub", "https://mfw09.org/e/episode-two-dub")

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
            listOf("ntwwju5fb.org", "playmogo.com", "mfw09.org"),
            detail.episodes.single().servers.map { java.net.URI(it.url).host },
        )
        assertEquals(listOf(false, false, true), detail.episodes.single().servers.map { it.dubbed })
    }

    @Test
    fun editionBookmarkFiltersServersAndKeepsTheRequestedEdition() = runBlocking {
        val catalog = AniWaveStreamCatalog { title }
        val sub = catalog.fullDetail(requireNotNull(streamWatch("https://aniwaves.stream/watch/one-piece-81553#sub")))
        val dub = catalog.fullDetail(requireNotNull(streamWatch("https://aniwaves.stream/watch/one-piece-81553#dub")))
        requireNotNull(sub)
        requireNotNull(dub)

        assertEquals(
            listOf("ntwwju5fb.org", "playmogo.com"),
            sub.episodes.single().servers.map { java.net.URI(it.url).host },
        )
        assertTrue(sub.episodes.single().servers.all { it.dubbed == false })
        assertEquals(listOf("mfw09.org"), dub.episodes.single().servers.map { java.net.URI(it.url).host })
        assertTrue(dub.episodes.single().servers.all { it.dubbed == true })
    }

    @Test
    fun episodeDetailsFetchTheSelectedEpisodePageForItsServers() = runBlocking {
        val requested = "https://aniwaves.stream/watch/one-piece-81553/ep-2#sub"
        val requests = mutableListOf<String>()
        val catalog = AniWaveStreamCatalog { url ->
            requests += url
            episodeTwo
        }
        val detail = catalog.fullDetail(requireNotNull(streamWatch(requested)))
        requireNotNull(detail)

        assertEquals(listOf("https://aniwaves.stream/watch/one-piece-81553/ep-2"), requests)
        assertEquals(
            listOf("ntwwju5fb.org", "playmogo.com"),
            detail.episodes.single { it.number == 2 }.servers.map { java.net.URI(it.url).host },
        )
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

    @Test
    fun providerUsesEditionAwareBookmarksForNativeStreamEpisodes() = runBlocking {
        val provider = AniWaveProvider(
            get = { title },
            postJson = { _, _ -> error("AniWave.cx must not be queried for native stream metadata") },
        )
        val sub = provider.load("https://aniwaves.stream/watch/one-piece-81553#sub") as AnimeLoadResponse
        val dub = provider.load("https://aniwaves.stream/watch/one-piece-81553#dub") as AnimeLoadResponse

        assertEquals(
            "https://aniwaves.stream/watch/one-piece-81553/ep-1#sub",
            sub.episodes.getValue(DubStatus.Subbed).single().data,
        )
        assertEquals(
            "https://aniwaves.stream/watch/one-piece-81553/ep-1#dub",
            dub.episodes.getValue(DubStatus.Dubbed).single().data,
        )
    }

    @Test
    fun nativeStreamAddsRecommendationsOnlyAfterAnExactCxTitleMatch() = runBlocking {
        val cxInfo = """{"status":"success","data":{
            "id":21,"title":{"english":"One Piece"},"format":"TV","year":1999,
            "episodes":[{"episodeNumber":1,"title":"Episode 1"}]}}"""
        val recommendations = """{"data":{"Media":{
            "id":21,"format":"TV","title":{"english":"One Piece"},"description":"Plot",
            "characters":{"edges":[]},"relations":{"edges":[]},"recommendations":{"nodes":[{
                "mediaRecommendation":{"id":8,"type":"ANIME","format":"TV",
                    "title":{"english":"Related Show"},
                    "coverImage":{"large":"https://img.test/related.jpg"},
                    "startDate":{"year":2024}}}]}}}}"""
        val provider = AniWaveProvider(
            get = { url ->
                when {
                    url == "https://aniwaves.stream/watch/one-piece-81553" -> title
                    url == "https://aniwave.cx/api-proxy/info/21?source=anilist" -> cxInfo
                    else -> error("Unexpected fixture request: $url")
                }
            },
            postJson = { url, body ->
                assertEquals("https://aniwave.cx/api/anilist", url)
                assertTrue(body.contains("recommendations(perPage: 8"))
                recommendations
            },
        )
        val loaded = provider.load("https://aniwaves.stream/watch/one-piece-81553")
        assertEquals(listOf("Related Show"), loaded.recommendations?.map { it.name })
        assertEquals(
            "https://aniwave.cx/watch/related-show-8/ep-1",
            loaded.recommendations?.single()?.url,
        )
    }
}

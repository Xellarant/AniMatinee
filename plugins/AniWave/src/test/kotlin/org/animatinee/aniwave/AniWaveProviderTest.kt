// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveProviderTest {
    private val titleUrl = "https://aniwave.si/series/example/"
    private val episodeUrl = "https://aniwave.si/example-episode-1-english-subbed/"
    private val poster = "https://aniwave.si/wp-content/uploads/2024/05/example.jpg"

    private val listedEpisode = """
        <div class="eplister"><ul><li data-index="0">
          <a href="$episodeUrl"><div class="epl-num">1</div>
          <div class="epl-title">Example Episode 1 English Subbed</div></a>
        </li></ul></div>
    """.trimIndent()

    private fun titlePage(kind: String, episodeList: String = listedEpisode) = """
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
        <div class="bixbox bxcl epcheck">$episodeList</div>
        </div>
    """.trimIndent()

    @Test
    fun eachShelfUsesItsOwnRequestAndAnEmptyOptionalShelfCanBeOmitted() = runBlocking<Unit> {
        val noMatches = """<div class="postbody"><div class="listupd"><h3>Not Found</h3></div></div>"""
        val movie = """<div class="postbody"><div class="listupd"><article class="bs"><div class="bsx">
            <a href="/series/example-movie/"><div class="tt"><h2>Example Movie</h2></div>
            <div class="typez">Movie</div></a></div></article></div></div>"""
        val provider = AniWaveProvider { url ->
            when (url) {
                "https://aniwave.si/series/?status=&type=movie&order=update" -> movie
                "https://aniwave.si/series/?genre%5B%5D=ecchi&status=&type=&order=update" -> movie.replace("Example Movie", "Ecchi Title")
                "https://aniwave.si/series/?genre%5B%5D=erotica&status=&type=&order=update" -> movie.replace("Example Movie", "Erotica Title")
                "https://aniwave.cx/api/home-widget?tab=updated-dub&page=1" -> """{"status":"success","items":[]}"""
                "https://aniwave.si/series/?status=&type=&order=update" -> noMatches
                else -> error("Unexpected category URL")
            }
        }
        val sections = provider.mainPage
        assertTrue(sections.any { it.name == "Trending" })
        assertTrue(sections.any { it.name == "Recently Subbed" })
        assertEquals("https://aniwave.cx", provider.mainUrl)
        assertEquals("English Dubbed", sections.first().name)
        assertEquals("DUBBED", sections.first().data)
        // Required membership is checked independently by EstablishedFeaturesTest; additions may grow this list.
        assertTrue(sections.any { it.name == "Ecchi" && it.data == "ECCHI" })
        assertTrue(sections.any { it.name == "Erotica" && it.data == "EROTICA" })
        assertEquals(sections.size, sections.distinctBy { it.data }.size)
        fun request(name: String) = sections.single { it.name == name }.let {
            MainPageRequest(it.name, it.data, it.horizontalImages)
        }
        val movies = provider.getMainPage(1, MainPageRequest("Movies", "MOVIES", false)).items.single()
        assertEquals("Movies", movies.name)
        assertEquals("Example Movie", movies.list.single().name)
        for (genre in listOf("Ecchi", "Erotica")) {
            val row = provider.getMainPage(1, MainPageRequest(genre, genre.uppercase(), false)).items.single()
            assertEquals(genre, row.name)
            assertEquals("$genre Title", row.list.single().name)
        }
        assertTrue(provider.getMainPage(1, request("English Dubbed")).items.flatMap { it.list }.isEmpty())
        assertTrue(provider.getMainPage(1, MainPageRequest("Recently Updated", "catalog", false)).items.isEmpty())
    }

    @Test
    fun homeKeepsStreamResultsWhenLegacyDiscoveryFails() = runBlocking {
        val stream = """<div id="list-items"><div class="item">
          <a href="/watch/stream-title-701">
            <img src="https://img.test/stream.jpg"><div class="meta"><div class="right">TV</div></div>
          </a><div class="info"><a class="name" href="/watch/stream-title-701">Stream Title</a></div>
        </div></div>"""
        val provider = AniWaveProvider { url ->
            when (url) {
                "https://aniwave.si/series/?status=&type=&order=update" ->
                    throw AniWaveRequestException(
                        AniWaveFailure.at(AniWaveStage.CATALOG, url, AniWaveProblem.HTTP, 503),
                    )
                "https://aniwaves.stream/browse/new" -> stream
                else -> error("Unexpected discovery URL: $url")
            }
        }

        val response = provider.getMainPage(1, MainPageRequest("Recently Updated", "catalog", false))

        assertEquals(listOf("Stream Title"), response.items.single().list.map { it.name })
    }

    @Test
    fun genreSearchUsesTheGenreRouteAndLeavesPlainTitleSearchUnchanged() = runBlocking {
        val action = """<div class="postbody"><div class="listupd"><article class="bs"><div class="bsx">
            <a href="/series/action-title/"><div class="tt"><h2>Action Title</h2></div>
            <div class="typez">Anime</div></a></div></article></div></div>"""
        val streamAction = """<div id="list-items"><div class="item">
          <div class="ani poster"><a href="/watch/action-title-700">
            <img src="https://img.test/action.jpg"><div class="meta"><div class="right">TV</div></div>
          </a></div><div class="info"><a class="name d-title" href="/watch/action-title-700">Action Title</a></div>
        </div><div class="item">
          <div class="ani poster"><a href="/watch/stream-only-701">
            <img src="https://img.test/stream.jpg"><div class="meta"><div class="right">TV</div></div>
          </a></div><div class="info"><a class="name d-title" href="/watch/stream-only-701">Stream Only</a></div>
        </div></div>"""
        val sciFi = action.replace("action-title", "sci-fi-title").replace("Action Title", "Sci-Fi Title")
        val sliceOfLife = action.replace("action-title", "slice-of-life-title").replace("Action Title", "Slice of Life Title")
        val genreRequests = mutableListOf<String>()
        val genreProvider = AniWaveProvider { url ->
            genreRequests += url
            when (url) {
                "https://aniwave.si/genres/action/" -> action
                "https://aniwaves.stream/genre/action" -> streamAction
                "https://aniwave.si/genres/sci-fi/" -> sciFi
                "https://aniwave.si/genres/slice-of-life/" -> sliceOfLife
                "https://aniwave.si/genres/unknown/" -> """<div class="postbody"><div class="listupd"><h3>Not Found</h3></div></div>"""
                "https://aniwaves.stream/genre/sci-fi",
                "https://aniwaves.stream/genre/slice-of-life",
                "https://aniwaves.stream/genre/unknown",
                -> """<div id="list-items"></div>"""
                else -> error("Unexpected genre URL: $url")
            }
        }

        assertEquals(listOf("Action Title", "Stream Only"), genreProvider.search("genre: Action").map { it.name })
        assertEquals(listOf("Sci-Fi Title"), genreProvider.search("GENRE:Sci Fi").map { it.name })
        assertEquals(listOf("Slice of Life Title"), genreProvider.search("genre: Slice of Life").map { it.name })
        assertEquals(
            setOf(
                "https://aniwave.si/genres/action/",
                "https://aniwaves.stream/genre/action",
                "https://aniwave.si/genres/sci-fi/",
                "https://aniwaves.stream/genre/sci-fi",
                "https://aniwave.si/genres/slice-of-life/",
                "https://aniwaves.stream/genre/slice-of-life",
            ),
            genreRequests.toSet(),
        )
        assertTrue(genreProvider.search("genre:unknown").isEmpty())

        val titleRequests = mutableListOf<String>()
        var titleSearchBody: String? = null
        val titleProvider = AniWaveProvider(
            get = { url ->
                titleRequests += url
                ""
            },
            postJson = { _, body ->
                titleSearchBody = body
                """{"data":{"Page":{"media":[]}}}"""
            },
        )
        assertTrue(titleProvider.search("Action").isEmpty())
        assertEquals(listOf("https://aniwaves.stream/search?keyword=Action"), titleRequests)
        assertTrue(titleSearchBody.orEmpty().contains(""""search":"Action""""))
    }

    @Test
    fun catalogMergeKeepsSameNamedPreferredSeasonsAndDropsOnlyCrossCatalogDuplicates() = runBlocking {
        val legacy = """<div class="postbody"><div class="listupd">
            <article class="bs"><div class="bsx"><a href="/series/shared-legacy/">
              <div class="tt"><h2>Shared Title</h2></div><div class="typez">Anime</div>
            </a></div></article>
            <article class="bs"><div class="bsx"><a href="/series/legacy-only/">
              <div class="tt"><h2>Legacy Only</h2></div><div class="typez">Anime</div>
            </a></div></article>
        </div></div>"""
        val stream = """<div id="list-items">
            <div class="item"><a href="/watch/shared-700"><div class="meta"><div class="right">TV</div></div></a>
              <div class="info"><a class="name" href="/watch/shared-700">Shared Title</a></div></div>
            <div class="item"><a href="/watch/shared-701"><div class="meta"><div class="right">TV</div></div></a>
              <div class="info"><a class="name" href="/watch/shared-701">Shared Title</a></div></div>
        </div>"""
        val provider = AniWaveProvider { url ->
            when (url) {
                "https://aniwave.si/genres/action/" -> legacy
                "https://aniwaves.stream/genre/action" -> stream
                else -> error("Unexpected genre URL: $url")
            }
        }

        val results = provider.search("genre: action")

        assertEquals(listOf("Shared Title", "Shared Title", "Legacy Only"), results.map { it.name })
        assertEquals(
            listOf("https://aniwaves.stream/watch/shared-700", "https://aniwaves.stream/watch/shared-701"),
            results.take(2).map { it.url },
        )
    }

    @Test
    fun animeDetailsExposePreviewsAndTheEpisodePageAsThePlaybackBookmark() = runBlocking {
        val provider = AniWaveProvider({ url ->
            assertEquals(titleUrl, url)
            titlePage("Anime")
        }, { _, _ -> """{"data":{"Page":{"media":[]}}}""" })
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
    fun legacyDetailsUseOptionalCxMetadataForPolishedPresentation() = runBlocking {
        val legacy = """
            <div class="postbody"><div class="bigcontent"><div class="thumbook"><div class="thumb"></div></div>
              <div class="infox"><h1 class="entry-title">Example (Sub)</h1>
                <div class="spe"><span><b>Released:</b> 2024</span><span><b>Duration:</b> Unknown</span>
                  <span><b>Type:</b> Anime</span></div>
              </div>
            </div><div class="synp"><div class="entry-content"></div></div>
            <div class="eplister"><ul><li><a href="$episodeUrl"><div class="epl-num">1</div>
              <div class="epl-title">Example (Sub) Episode 1</div></a></li></ul></div></div>
        """.trimIndent()
        val cxInfo = """{"status":"success","data":{"id":77,"title":{"english":"Example"},"format":"TV",
            "year":2024,"poster":"https://img.test/poster.jpg","banner":"https://img.test/banner.jpg",
            "genres":["Action"],"duration":24,"ageRating":"PG-13",
            "episodes":[{"episodeNumber":1,"title":"Example Episode 1","thumbnail":"https://img.test/episode.jpg",
                "synopsis":"Episode plot"}]}}"""
        val search = """{"data":{"Page":{"media":[{"id":77,"title":{"english":"Example"},
            "format":"TV","year":2024}]}}}"""
        val metadata = """{"data":{"Media":{"id":77,"format":"TV","title":{"english":"Example"},
            "description":"Enriched synopsis","averageScore":82,"characters":{"edges":[]},"relations":{"edges":[]},
            "recommendations":{"nodes":[{"mediaRecommendation":{"id":88,"type":"ANIME","format":"TV",
              "title":{"english":"Related"},"coverImage":{"large":"https://img.test/related.jpg"},
              "startDate":{"year":2025}}}]}}}}"""

        val provider = AniWaveProvider(
            get = { url ->
                when (url) {
                    titleUrl -> legacy
                    "https://aniwave.cx/api-proxy/info/77?source=anilist" -> cxInfo
                    else -> error("Unexpected metadata request: $url")
                }
            },
            postJson = { url, body ->
                assertEquals("https://aniwave.cx/api/anilist", url)
                if (body.contains(""""search":"Example"""")) search else metadata
            },
        )

        val detail = provider.load(titleUrl) as AnimeLoadResponse
        assertEquals("Enriched synopsis", detail.plot)
        assertEquals("https://img.test/poster.jpg", detail.posterUrl)
        assertEquals("https://img.test/banner.jpg", detail.backgroundPosterUrl)
        assertEquals(listOf("Action"), detail.tags)
        assertEquals(2024, detail.year)
        assertEquals(24, detail.duration)
        assertEquals("PG-13", detail.contentRating)
        assertTrue(detail.score != null)
        assertEquals(listOf("Related"), detail.recommendations?.map { it.name })

        val episode = detail.episodes.getValue(DubStatus.Subbed).single()
        assertEquals("https://img.test/episode.jpg", episode.posterUrl)
        assertEquals("Episode plot", episode.description)
    }

    @Test
    fun completeLegacyDetailsStillUseOptionalCxMetadataAndEpisodePreviews() = runBlocking {
        val legacy = """
            <div class="postbody"><div class="bigcontent"><div class="thumbook">
              <div class="thumb"><img src="$poster"></div></div>
              <div class="infox"><h1 class="entry-title">Example</h1>
                <div class="spe"><span><b>Released:</b> 2024</span><span><b>Duration:</b> 24 min.</span>
                  <span><b>Type:</b> Anime</span></div>
                <div class="genxed"><a>Adventure</a></div>
              </div>
            </div><div class="synp"><div class="entry-content">Legacy synopsis</div></div>
            <div class="eplister"><ul><li><a href="$episodeUrl"><div class="epl-num">1</div>
              <div class="epl-title">Example Episode 1</div></a></li></ul></div></div>
        """.trimIndent()
        val cxInfo = """{"status":"success","data":{"id":77,"title":{"english":"Example"},"format":"TV",
            "year":2024,"poster":"https://img.test/poster.jpg","banner":"https://img.test/banner.jpg",
            "genres":["Action"],"duration":24,"ageRating":"PG-13",
            "episodes":[{"episodeNumber":1,"title":"Example Episode 1","thumbnail":"https://img.test/episode.jpg",
                "synopsis":"Episode plot"}]}}"""
        val search = """{"data":{"Page":{"media":[{"id":77,"title":{"english":"Example"},
            "format":"TV","year":2024}]}}}"""
        val metadata = """{"data":{"Media":{"id":77,"format":"TV","title":{"english":"Example"},
            "description":"Enriched synopsis","averageScore":82,"characters":{"edges":[]},
            "relations":{"edges":[]},"recommendations":{"nodes":[{"mediaRecommendation":{
              "id":88,"type":"ANIME","format":"TV","title":{"english":"Related"},
              "coverImage":{"large":"https://img.test/related.jpg"},"startDate":{"year":2025}}}]}}}}"""

        val provider = AniWaveProvider(
            get = { url ->
                when (url) {
                    titleUrl -> legacy
                    "https://aniwave.cx/api-proxy/info/77?source=anilist" -> cxInfo
                    else -> error("Unexpected metadata request: $url")
                }
            },
            postJson = { url, body ->
                assertEquals("https://aniwave.cx/api/anilist", url)
                if (body.contains(""""search":"Example"""")) search else metadata
            },
        )

        val detail = provider.load(titleUrl) as AnimeLoadResponse

        assertEquals("Legacy synopsis", detail.plot)
        assertEquals(poster, detail.posterUrl)
        assertEquals("https://img.test/banner.jpg", detail.backgroundPosterUrl)
        assertEquals(listOf("Adventure", "Action"), detail.tags)
        assertEquals("PG-13", detail.contentRating)
        assertTrue(detail.score != null)
        assertEquals(listOf("Related"), detail.recommendations?.map { it.name })
        val episode = detail.episodes.getValue(DubStatus.None).single()
        assertEquals("https://img.test/episode.jpg", episode.posterUrl)
        assertEquals("Episode plot", episode.description)
    }

    @Test
    fun cxDetailsExposeValidatedRecommendations() = runBlocking {
        val provider = AniWaveProvider(
            get = { url ->
                assertEquals("https://aniwave.cx/api-proxy/info/7?source=anilist", url)
                """{"status":"success","data":{"id":7,"title":{"english":"Show"},"format":"TV",
                    "year":2024,"episodes":[{"episodeNumber":1}]}}"""
            },
            postJson = { url, body ->
                assertEquals("https://aniwave.cx/api/anilist", url)
                assertTrue(body.contains("recommendations"))
                """{"data":{"Media":{"id":7,"format":"TV","title":{"english":"Show"},"description":"Plot",
                    "recommendations":{"nodes":[
                      {"mediaRecommendation":{"id":8,"type":"ANIME","format":"TV",
                        "title":{"english":"Related Show"},"coverImage":{"large":"https://img.test/related.jpg"},
                        "startDate":{"year":2024}}}
                    ]}}}}"""
            },
        )

        val detail = provider.load("https://aniwave.cx/watch/show-7/ep-1") as AnimeLoadResponse

        assertEquals(listOf("Related Show"), detail.recommendations?.map { it.name })
        assertEquals(
            "https://aniwave.cx/watch/related-show-8/ep-1",
            detail.recommendations?.single()?.url,
        )
    }

    @Test
    fun emptyEditionsExplainAvailabilityAndKeepTheirPreview() = runBlocking {
        val emptyList = """
            <div class="lastend">
              <a href="#"><span>First Episode</span></a>
              <a href="$titleUrl"><span>New Episode</span></a>
            </div>
            <div class="eplister"><ul></ul></div>
        """.trimIndent()
        val html = titlePage("Anime", emptyList)
        val detail = AniWaveProvider { html }.load(titleUrl) as AnimeLoadResponse
        assertTrue(detail.episodes.isEmpty())
        assertTrue(detail.comingSoon)
        assertEquals(poster, detail.posterUrl)
        assertEquals("AniWave has no episode links for this edition.\n\nExample synopsis.", detail.plot)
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

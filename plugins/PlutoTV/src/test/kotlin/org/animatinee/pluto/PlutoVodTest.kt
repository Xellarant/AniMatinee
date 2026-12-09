package org.animatinee.pluto

import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PlutoVodTest {
    // Synthetic IDs and paths. The US probe established id in search, _id in VOD
    // entries/episodes, a bare array in the items response, and stitched.path
    // on the sampled film/episode. The interceptor answers every request locally.
    private class Fixture(private val artwork: Map<String, String> = emptyMap()) {
        val requestedIds = mutableListOf<List<String>>()
        val catalogRequests = mutableListOf<HttpUrl>()
        var categoriesBody: ((HttpUrl) -> String)? = null
        val guestToken = "fixture.guest.token"
        var ticket = "original-ticket"
        private val film = "film01"
        private val series = "series02"
        private val episode = "episode03"

        private fun imageFields(record: String) = artwork[record]?.let { ",$it" }.orEmpty()

        private fun movieJson(source: String) = """
            {"_id":"$film","type":"movie","name":"Fixture Movie","genre":"Adventure",
             "originalContentDuration":5400000,"description":"Fixture plot",
             "stitched":{"path":"/vod/$film/master.m3u8?ticket=$ticket"}${imageFields("$source-film")}}
        """.trimIndent()

        private fun seriesJson(source: String) = """
            {"_id":"$series","name":"Fixture Series","type":"series","genre":"Adventure"${imageFields("$source-series")}}
        """.trimIndent()

        val client = PlutoClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val url = request.url
            val boot = url.host == "boot.pluto.tv" && url.encodedPath == "/v4/start"
            assertEquals(if (boot) null else "Bearer $guestToken", request.header("Authorization"))
            val body = when (url.encodedPath) {
                "/v4/start" -> """
                    {"isSuspicious":false,"refreshInSec":300,"sessionToken":"$guestToken",
                     "session":{"countryCode":"US"},
                     "servers":{"vod":"https://vod.pluto.tv","search":"https://search.pluto.tv",
                                "stitcher":"https://stitcher.pluto.tv"}}
                """.trimIndent()
                "/v4/vod/categories" -> {
                    catalogRequests.add(url)
                    categoriesBody?.invoke(url) ?: """
                    {"categories":[{"_id":"shelf01","name":"Anime Adventure","items":[${movieJson("catalog")},${seriesJson("catalog")}]}]}
                    """.trimIndent()
                }
                "/v1/search" -> """
                    {"data":[{"id":"$series","type":"series","name":"Fixture Series"},
                             {"id":"live01","type":"channel","name":"Fixture Live"},
                             {"id":"$film","type":"movie","name":"Fixture Movie"},
                             {"id":"$series","type":"series","name":"Fixture Series"}]}
                """.trimIndent()
                "/v4/vod/items" -> {
                    val ids = requireNotNull(url.queryParameter("ids")).split(',')
                    requestedIds.add(ids)
                    // Deliberately return VOD detail in a different order than search.
                    listOf(film to movieJson("detail"), series to seriesJson("detail"))
                        .filter { it.first in ids }
                        .joinToString(prefix = "[", postfix = "]") { it.second }
                }
                "/v4/vod/series/$series/seasons" -> """
                    {"_id":"$series","name":"Fixture Series","seasons":[{"number":2,"episodes":[
                      {"_id":"$episode","type":"episode","name":"Fixture Episode","season":2,"number":3,
                       "originalContentDuration":1440000,
                       "stitched":{"path":"/vod/$episode/master.m3u8?ticket=$ticket"}${imageFields("episode")}}
                    ]}]}
                """.trimIndent()
                else -> error("Unexpected fixture request to ${url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())
    }

    private fun card(id: String, name: String, genre: String = "Anime") =
        """{"_id":"$id","type":"series","genre":"$genre","name":"$name"}"""

    private fun shelf(name: String, vararg cards: String, id: String = "original") =
        """{"_id":"$id","name":"$name","items":[${cards.joinToString(",")}]}"""

    private suspend fun home(provider: PlutoProvider) =
        provider.getMainPage(1, provider.mainPage.first().let { MainPageRequest(it.name, it.data, it.horizontalImages) }).items

    @Test
    fun englishShelfPagesThroughNamesAndFetchesOnlyTheMatchingShelfOnce() = runBlocking {
        val fixture = Fixture()
        val dub = card("dub", "Series (English Dubbed)")
        val movie = card("film", "Film [English-Language Version]")
        val curated = card("curated", "A Pluto Pick", "Adventure")
        val first = shelf("Anime Shows", dub, movie, card("sub", "Series (English Subtitled)"), card("unknown", "Film [Dubbed]"))
        val other = shelf("Movies", card("drama", "Drama (English Dubbed)", "Drama"))
        fixture.categoriesBody = { url ->
            val page = url.queryParameter("page")
            when {
                page == null -> """{"categories":[$first,$other]}"""
                page == "1" -> {
                    assertEquals("false", url.queryParameter("includeItems"))
                    assertEquals("1000", url.queryParameter("offset"))
                    val entries = List(1000) { """{"name":"Other Shelf"}""" }.joinToString(",")
                    """{"page":1,"offset":1000,"totalPages":2,"categories":[$entries]}"""
                }
                page == "2" -> """{"page":2,"offset":1000,"totalPages":2,"categories":[null,{"_id":"eng","name":"Anime Favorites in English"}]}"""
                page == "1002" -> {
                    assertEquals("true", url.queryParameter("includeItems"))
                    assertEquals("1", url.queryParameter("offset"))
                    val row = shelf("Anime Favorites in English", curated, dub, dub, id = "eng")
                    """{"page":1002,"offset":1,"categories":[$row]}"""
                }
                else -> error("Unexpected category page $page")
            }
        }
        val provider = PlutoProvider(fixture.client)
        repeat(2) {
            val rows = home(provider)
            assertEquals(listOf("Anime Favorites in English", "Anime Shows", "Movies"), rows.map { it.name })
            assertEquals(listOf("A Pluto Pick", "Series (English Dubbed)"), rows.first().list.map { it.name })
            assertEquals(TvType.Anime, rows.first().list.first().type)
            assertEquals(4, rows[1].list.size)
        }
        assertEquals(listOf(null, "1", "2", "1002"), fixture.catalogRequests.map { it.queryParameter("page") })
        assertEquals(emptyList<String>(), fixture.requestedIds.flatten())
    }

    @Test
    fun existingEnglishShelfIsPromotedInPlaceWithoutAnotherRequest() = runBlocking {
        val fixture = Fixture()
        val original = shelf("Original", card("a", "Original", "Movies"))
        val native = shelf("Anime Favorites in English", card("b", "English Favorite"))
        fixture.categoriesBody = { """{"categories":[$original,$native]}""" }
        val rows = home(PlutoProvider(fixture.client))
        assertEquals(listOf("Anime Favorites in English", "Original"), rows.map { it.name })
        assertEquals(1, fixture.catalogRequests.size)
    }

    @Test
    fun missingMovedOrUnavailableEnglishShelfFallsBackToExplicitAnimeEditions() = runBlocking {
        val sub = card("sub", "Show (English Subtitled)")
        val dub = card("dub", "Series (English Dubbed)")
        val english = card("en", "Film [English-Language Version]")
        val ambiguous = card("unknown", "Film [Dubbed]")
        val shortDub = card("short", "Another Series (English Dub)")
        val first = shelf("Anime Shows", sub, dub, english, ambiguous, dub, shortDub)
        val drama = shelf("Drama", card("other", "Drama (English Dubbed)", "Drama"))
        val directory = """{"page":1,"offset":1000,"totalPages":1,"categories":[{"_id":"eng","name":"Anime Favorites in English"}]}"""
        for (scenario in listOf("missing", "offline", "changed id", "changed name")) {
            val fixture = Fixture()
            fixture.categoriesBody = { url ->
                when {
                    url.queryParameter("page") == null -> """{"categories":[$first,$drama]}"""
                    scenario == "offline" -> throw java.io.IOException("Fixture offline")
                    scenario == "missing" -> """{"page":1,"offset":1000,"totalPages":1,"categories":[]}"""
                    url.queryParameter("includeItems") == "false" -> directory
                    else -> {
                        val name = if (scenario == "changed name") "Talk Shows" else "Anime Favorites in English"
                        val id = if (scenario == "changed id") "other" else "eng"
                        val moved = shelf(name, card("wrong", "Wrong Show"), id = id)
                        """{"page":1,"offset":1,"categories":[$moved]}"""
                    }
                }
            }
            val rows = home(PlutoProvider(fixture.client))
            assertEquals(scenario, listOf("Anime in English", "Anime Shows", "Drama"), rows.map { it.name })
            assertEquals(scenario, listOf("Series (English Dubbed)", "Film [English-Language Version]", "Another Series (English Dub)"),
                rows.first().list.map { it.name })
        }
    }

    @Test
    fun searchHydratesVodIdsInRelevanceOrderAndOmitsLiveAndDuplicates() = runBlocking {
        val fixture = Fixture()
        val titles = fixture.client.search("Fixture")
        assertEquals(listOf("series02", "film01"), titles.map { it.id })
        assertEquals(listOf("series02", "film01"), fixture.requestedIds.flatten())
        assertEquals("Fixture Movie", titles.last().name)
        assertEquals(90, titles.last().durationMinutes)
    }

    @Test
    fun savedMovieAndEpisodeLinksUseOnlyStableIdsAndKeepAnimeShelfTypes() = runBlocking {
        val fixture = Fixture()
        val provider = PlutoProvider(fixture.client)
        val hits = requireNotNull(provider.search("Fixture")).associateBy { it.name }
        val seriesHit = hits.getValue("Fixture Series")
        val movieHit = hits.getValue("Fixture Movie")
        val movieUrl = "https://pluto.tv/#animatinee-vod/movie/film01"
        val seriesUrl = "https://pluto.tv/#animatinee-vod/series/series02"
        assertEquals(TvType.AnimeMovie, movieHit.type)
        assertEquals(TvType.Anime, seriesHit.type)
        assertEquals(movieUrl, movieHit.url)
        assertEquals(seriesUrl, seriesHit.url)

        val movie = provider.load(movieHit.url) as MovieLoadResponse
        val show = provider.load(seriesHit.url) as TvSeriesLoadResponse
        assertEquals(listOf(null), fixture.catalogRequests.map { it.queryParameter("page") })
        val ep = show.episodes.single()
        assertEquals(TvType.AnimeMovie, movie.type)
        assertEquals(TvType.Anime, show.type)
        assertEquals(movieUrl, movie.dataUrl)
        assertEquals("$seriesUrl/episode/episode03", ep.data)
        assertEquals(2, ep.season)
        assertEquals(3, ep.episode)
    }

    // Synthetic URLs use the field paths and aspect ratios observed in the US
    // artwork probe. Home cards come from categories; search cards use VOD items.
    private val imageBase = "https://images.pluto.tv"

    private fun titleArtwork(record: String) = """
        "covers":[
          {"aspectRatio":"1:1","url":"$imageBase/$record-square.jpg"},
          {"aspectRatio":"16:9","url":"$imageBase/$record-wide.jpg"},
          {"aspectRatio":"347:500","url":"$imageBase/$record-portrait.jpg"}
        ],
        "poster16_9":{"path":"$imageBase/$record-landscape.jpg"},
        "featuredImage":{"path":"$imageBase/$record-featured.jpg"}
    """.trimIndent()

    private suspend fun homePosters(provider: PlutoProvider): Map<String, String?> {
        val section = provider.mainPage.first()
        val request = MainPageRequest(section.name, section.data, section.horizontalImages)
        return provider.getMainPage(1, request).items.flatMap { it.list }.associate { it.name to it.posterUrl }
    }

    @Test
    fun homeSearchAndDetailsUsePortraitCoversAndEpisodesUseLandscapePreviews() = runBlocking {
        val records = listOf("catalog-film", "catalog-series", "detail-film", "detail-series")
        val artwork = records.associateWith(::titleArtwork) + ("episode" to """
            "covers":[{"aspectRatio":"16:9","url":"$imageBase/episode-cover.jpg"}],
            "poster16_9":{"path":"$imageBase/episode-preview.jpg"}
        """.trimIndent())
        val provider = PlutoProvider(Fixture(artwork).client)
        val home = homePosters(provider)
        val search = provider.search("Fixture").associateBy { it.name }
        for ((name, kind) in mapOf("Fixture Movie" to "film", "Fixture Series" to "series")) {
            assertEquals("$imageBase/catalog-$kind-portrait.jpg", home.getValue(name))
            val hit = search.getValue(name)
            assertEquals("$imageBase/detail-$kind-portrait.jpg", hit.posterUrl)
            val detail = provider.load(hit.url)
            assertEquals(hit.posterUrl, detail.posterUrl)
            assertEquals("$imageBase/detail-$kind-featured.jpg", detail.backgroundPosterUrl)
            if (kind == "series") {
                val episodes = (detail as TvSeriesLoadResponse).episodes
                assertEquals("$imageBase/episode-preview.jpg", episodes.single().posterUrl)
            }
        }
    }

    @Test
    fun malformedOptionalArtworkKeepsTitlesAndSelectsAvailableWideImages() = runBlocking {
        val artwork = mapOf(
            "catalog-film" to """
                "covers":{"url":"$imageBase/not-an-array.jpg"},
                "featuredImage":{"path":["$imageBase/not-a-string.jpg"]},
                "poster16_9":{"path":"https://cdn.images.pluto.tv/film.jpg"}
            """.trimIndent(),
            "catalog-series" to titleArtwork("catalog-series"),
            "detail-film" to """
                "featuredImage":{"path":"http://images.pluto.tv/insecure.jpg"},
                "poster16_9":{"path":"$imageBase/film-landscape.jpg"},
                "covers":[{"aspectRatio":"16:9","url":"$imageBase/film-wide.jpg"}]
            """.trimIndent(),
            "detail-series" to """
                "featuredImage":{"path":"https://guest@images.pluto.tv/credentials.jpg"},
                "poster16_9":{"path":"$imageBase/fragment.jpg#unsafe"},
                "covers":[{"aspectRatio":"16:9","url":"$imageBase/series-wide.jpg"}]
            """.trimIndent(),
            "episode" to """
                "poster16_9":{"path":"https://images.pluto.tv:8443/not-default.jpg"},
                "covers":[null,{"aspectRatio":"16:9","url":false},
                          {"aspectRatio":"1:1","url":"$imageBase/episode-square.jpg"},
                          {"aspectRatio":"16:9","url":"$imageBase/episode-wide.jpg"}]
            """.trimIndent(),
        )
        val provider = PlutoProvider(Fixture(artwork).client)
        val home = homePosters(provider)
        assertNull(home.getValue("Fixture Movie"))
        assertEquals("$imageBase/catalog-series-portrait.jpg", home.getValue("Fixture Series"))
        val hits = provider.search("Fixture").associateBy { it.name }
        val movie = provider.load(hits.getValue("Fixture Movie").url)
        val series = provider.load(hits.getValue("Fixture Series").url) as TvSeriesLoadResponse
        assertEquals("$imageBase/film-landscape.jpg", movie.backgroundPosterUrl)
        assertEquals("$imageBase/series-wide.jpg", series.backgroundPosterUrl)
        assertEquals("$imageBase/episode-wide.jpg", series.episodes.single().posterUrl)
    }

    @Test
    fun genericPlutoImageYieldsToEpisodeScreenshotOrSeriesArtwork() = runBlocking {
        val generic = "$imageBase/assets/images/default/vod.screenshot16_9-default.jpg"
        val still = "$imageBase/episodes/episode03/screenshot16_9.jpg?fm=jpg&h=540&w=960"
        val banner = "$imageBase/series/series02/featuredImage.jpg"
        for ((cover, expected) in listOf(still to still, generic to banner)) {
            val artwork = mapOf(
                "detail-series" to """"featuredImage":{"path":"$banner"}""",
                "episode" to """
                    "poster16_9":{"path":"$generic"},
                    "covers":[{"aspectRatio":"16:9","url":"$cover"}]
                """.trimIndent(),
            )
            val provider = PlutoProvider(Fixture(artwork).client)
            val series = provider.load("https://pluto.tv/#animatinee-vod/series/series02") as TvSeriesLoadResponse
            assertEquals(expected, series.episodes.single().posterUrl)
        }
    }

    @Test
    fun episodeCanUseItsRemainingCoverWhenSeriesArtworkIsMissing() = runBlocking {
        val artwork = mapOf("episode" to """
            "covers":[{"aspectRatio":"1:1","url":"$imageBase/only-cover.jpg"}]
        """.trimIndent())
        val provider = PlutoProvider(Fixture(artwork).client)
        val series = provider.load("https://pluto.tv/#animatinee-vod/series/series02") as TvSeriesLoadResponse
        assertNull(series.posterUrl)
        assertNull(series.backgroundPosterUrl)
        assertEquals("$imageBase/only-cover.jpg", series.episodes.single().posterUrl)
    }

    @Test
    fun playbackResolvesUpdatedStitchedPathsFromSavedIds() = runBlocking {
        val fixture = Fixture()
        val original = requireNotNull(fixture.client.playback("film01"))
        assertEquals("original-ticket", original.url.queryParameter("ticket"))
        fixture.ticket = "new-ticket"
        val movie = requireNotNull(fixture.client.playback("film01"))
        val episode = requireNotNull(fixture.client.playback("series02", "episode03"))
        assertEquals("/v2/vod/film01/master.m3u8", movie.url.encodedPath)
        assertEquals("/v2/vod/episode03/master.m3u8", episode.url.encodedPath)
        for (playback in listOf(movie, episode)) {
            assertEquals("new-ticket", playback.url.queryParameter("ticket"))
            assertEquals("Bearer ${fixture.guestToken}", playback.authorization)
            assertFalse(playback.url.toString().contains(fixture.guestToken))
        }
    }
}

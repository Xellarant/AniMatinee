package org.animatinee.pluto

import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PlutoVodTest {
    // Synthetic IDs and paths. The US probe established id in search, _id in VOD
    // entries/episodes, a bare array in the items response, and stitched.path
    // on the sampled film/episode. The interceptor answers every request locally.
    private class Fixture {
        val requestedIds = mutableListOf<List<String>>()
        val guestToken = "fixture.guest.token"
        var ticket = "original-ticket"
        private val film = "film01"
        private val series = "series02"
        private val episode = "episode03"

        private fun movieJson() = """
            {"_id":"$film","type":"movie","name":"Fixture Movie","genre":"Adventure",
             "originalContentDuration":5400000,"description":"Fixture plot",
             "stitched":{"path":"/vod/$film/master.m3u8?ticket=$ticket"}}
        """.trimIndent()

        private val seriesJson = """{"_id":"$series","name":"Fixture Series","type":"series","genre":"Adventure"}"""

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
                "/v4/vod/categories" -> """
                    {"categories":[{"_id":"shelf01","name":"Anime Adventure","items":[${movieJson()},$seriesJson]}]}
                """.trimIndent()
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
                    listOf(film to movieJson(), series to seriesJson)
                        .filter { it.first in ids }
                        .joinToString(prefix = "[", postfix = "]") { it.second }
                }
                "/v4/vod/series/$series/seasons" -> """
                    {"_id":"$series","name":"Fixture Series","seasons":[{"number":2,"episodes":[
                      {"_id":"$episode","type":"episode","name":"Fixture Episode","season":2,"number":3,
                       "originalContentDuration":1440000,
                       "stitched":{"path":"/vod/$episode/master.m3u8?ticket=$ticket"}}
                    ]}]}
                """.trimIndent()
                else -> error("Unexpected fixture request to ${url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())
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
        val ep = show.episodes.single()
        assertEquals(TvType.AnimeMovie, movie.type)
        assertEquals(TvType.Anime, show.type)
        assertEquals(movieUrl, movie.dataUrl)
        assertEquals("$seriesUrl/episode/episode03", ep.data)
        assertEquals(2, ep.season)
        assertEquals(3, ep.episode)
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

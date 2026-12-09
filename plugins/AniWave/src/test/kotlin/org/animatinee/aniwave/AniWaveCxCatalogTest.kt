// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveCxCatalogTest {
    private val base = "https://cx.test"
    private val postNever: suspend (String, String) -> String = { _, _ -> error("Unexpected POST") }
    private val getNever: suspend (String) -> String = { error("Unexpected GET") }

    private fun row(id: Int) = """{"id":$id,"title":{"english":"Title $id"},"format":"TV"}"""

    @Test fun nativeSearchUsesGraphqlVariablesAndCanonicalWatchLinks() = runBlocking {
        var requestCount = 0
        val catalog = AniWaveCxCatalog(base, getNever) { url, body ->
            requestCount++
            assertEquals("$base/api/anilist", url)
            val request = ObjectMapper().readTree(body)
            assertEquals("Dragon \"Ball\"", request.at("/variables/search").asText())
            assertTrue(request.path("query").asText().contains("media(type: ANIME, search:"))
            """{"data":{"Page":{"media":[
                {"id":170083,"title":{"english":"Dragon Ball DAIMA","romaji":"Dragon Ball Daima"},
                 "coverImage":{"large":"https://img.test/card.jpg"},"format":"TV","startDate":{"year":2024}},
                ${row(170083)},{"id":9,"title":{"romaji":"銀河"},"format":"MOVIE"},
                {"id":17,"title":null},{"id":0,"title":{"english":"Invalid"}}
            ]}}}"""
        }
        assertTrue(catalog.search("   ").isEmpty())
        val found = catalog.search(" Dragon \"Ball\" ")
        assertEquals(1, requestCount)
        assertEquals(listOf(170083, 9), found.map { it.id })
        assertEquals("$base/watch/dragon-ball-daima-170083/ep-1", found[0].url)
        assertEquals(listOf("Dragon Ball DAIMA", "Dragon Ball Daima"), found[0].aliases)
        assertEquals(2024, found[0].year)
        assertEquals("https://img.test/card.jpg", found[0].poster)
        assertEquals("$base/watch/9/ep-1", found[1].url)
    }

    @Test fun widgetDeduplicatesOverlapsAndStopsWhenPublisherRepeatsPageOne() = runBlocking {
        val requests = mutableListOf<String>()
        val catalog = AniWaveCxCatalog(base, { url ->
            requests += url
            val ids = when (url.substringAfterLast('=')) {
                "1" -> listOf(21, 20)
                "2" -> listOf(20, 29)
                "3" -> listOf(21, 20)
                else -> error("Request past the end of the shelf")
            }
            """{"status":"success","items":[${ids.joinToString(",") { row(it) }}]}"""
        }, postNever)
        assertEquals(listOf(29), catalog.home(2, AniWaveCxShelf.DUBBED).cards.map { it.id })
        assertTrue(catalog.home(8, AniWaveCxShelf.DUBBED).cards.isEmpty())
        assertFalse(catalog.home(2, AniWaveCxShelf.DUBBED).hasNext)
        assertEquals(listOf(21, 20), catalog.home(1, AniWaveCxShelf.DUBBED).cards.map { it.id })
        assertEquals((1..3).map { "$base/api/home-widget?tab=updated-dub&page=$it" }, requests)
        assertTrue(catalog.home(0, AniWaveCxShelf.DUBBED).cards.isEmpty())
    }

    @Test fun detailUsesRealAiredRecordsAndIgnoresSummaryCounts() = runBlocking {
        val catalog = AniWaveCxCatalog(base, { url ->
            assertEquals("$base/api-proxy/info/170083?source=anilist", url)
            """{"status":"success","data":{
                "id":170083,"title":{"english":"Dragon Ball DAIMA"},"synonyms":["DAIMA"],
                "format":"TV","year":2024,"genres":["Action"],"duration":25,
                "poster":"https://img.test/cover","banner":"https://img.test/banner",
                "synopsis":"<p>Goku &amp; friends.</p>","totalEpisodes":20,"nextAiring":{"episode":5},
                "episodes":[
                  {"episodeNumber":3,"title":"Three","airDate":"2024-10-25"},
                  {"episodeNumber":1,"title":"Conspiracy","synopsis":"<i>Preview</i>",
                   "airDate":"2024-10-11","thumbnail":"https://img.test/one"},
                  {"episodeNumber":1,"title":"Conspiracy","synopsis":"<i>Preview</i>",
                   "airDate":"2024-10-11","thumbnail":"https://img.test/one"},
                  {"episodeNumber":4,"title":"Conflicting A"},{"episodeNumber":4,"title":"Conflicting B"},
                  {"episodeNumber":2,"airDate":"2999-12-31"},{"episodeNumber":5},{"episodeNumber":0}
                ]}}"""
        }, postNever)
        val show = requireNotNull(catalog.detail("$base/watch/dragon-ball-daima-170083/ep-1#dub"))
        assertEquals(listOf("Dragon Ball DAIMA", "DAIMA"), show.card.aliases)
        assertEquals("Goku & friends.", show.plot)
        assertEquals("https://img.test/banner", show.banner)
        assertEquals(listOf("Action"), show.genres)
        assertEquals(25, show.duration)
        assertEquals(listOf(1, 3), show.episodes.map { it.number })
        assertEquals(AniWaveCxEpisode(1, "Conspiracy", "https://img.test/one", "Preview", "2024-10-11"), show.episodes.first())
    }

    @Test fun detailResolvesPublisherArtworkAtItsOriginAndPreservesAbsoluteImageUrls() = runBlocking {
        val absolute = "https://cdn.test/original%2Fstill.jpg?size=640%2B360"
        val catalog = AniWaveCxCatalog(base, { url ->
            assertEquals("$base/api-proxy/info/176496?source=anilist", url)
            """{"status":"success","data":{"id":176496,"title":{"english":"Solo Leveling Season 2"},
                "poster":"/i/p/poster.jpg","banner":"/i/b/banner.jpg","episodes":[
                {"episodeNumber":9,"thumbnail":"/i/e/episode.jpg?size=640%2B360"},
                {"episodeNumber":10,"thumbnail":"$absolute"},
                {"episodeNumber":11,"thumbnail":""},{"episodeNumber":12,"thumbnail":"not a URL"},
                {"episodeNumber":13,"thumbnail":"data:image/png;base64,abcd"}]}}"""
        }, postNever)
        val detail = requireNotNull(catalog.detail("$base/watch/title-176496/ep-1"))
        assertEquals("$base/i/p/poster.jpg", detail.card.poster)
        assertEquals("$base/i/b/banner.jpg", detail.banner)
        assertEquals(listOf("$base/i/e/episode.jpg?size=640%2B360", absolute, null, null, null), detail.episodes.map { it.poster })
    }

    @Test fun invalidArtUsesTheNextPublisherFieldWithoutRequestingAnImage() = runBlocking {
        val catalog = AniWaveCxCatalog(base, { url ->
            assertEquals("$base/api-proxy/info/7?source=anilist", url)
            """{"status":"success","data":{"id":7,"title":{"english":"Show"},"poster":"http://invalid.test/cover",
                "coverImage":{"extraLarge":"/i/p/cover.jpg"},"banner":"//other.test/banner","fanart":"/i/b/fanart.jpg"}}"""
        }, { _, _ ->
            """{"data":{"Page":{"media":[
                {"id":7,"title":{"english":"Show"},"poster":" ","coverImage":{"extraLarge":"/bad%escape","large":"/i/p/search.jpg"}},
                {"id":8,"title":{"english":"Show 2"},"coverImage":{"large":"https://cdn.test/cover.jpg"}},
                {"id":9,"title":{"english":"Show 3"},"poster":"https://user@cdn.test/a","coverImage":{"large":"bare.jpg"}}
            ]}}}"""
        })
        val detail = requireNotNull(catalog.detail("$base/watch/title-7/ep-1"))
        assertEquals("$base/i/p/cover.jpg", detail.card.poster)
        assertEquals("$base/i/b/fanart.jpg", detail.banner)
        assertEquals(listOf("$base/i/p/search.jpg", "https://cdn.test/cover.jpg", null), catalog.search("show").map { it.poster })
    }

    @Test fun unreleasedAndMissingEpisodesDoNotBecomePlayablePlaceholders() = runBlocking {
        for (fields in listOf(
            """"status":"NOT_YET_RELEASED","episodes":[{"episodeNumber":1}]""",
            """"nextAiring":{"episode":1},"episodes":[{"episodeNumber":1}]""",
            """"episodes":13""",
        )) {
            val catalog = AniWaveCxCatalog(base, {
                """{"status":"success","data":{"id":23,"title":{"english":"A Title"},$fields}}"""
            }, postNever)
            assertTrue(catalog.detail("$base/watch/23/ep-1")!!.episodes.isEmpty())
        }
    }

    @Test fun malformedOrForeignUrlsCannotFetchAnotherTitle() = runBlocking {
        val offline = AniWaveCxCatalog(base, getNever, postNever)
        for (url in listOf(
            "https://wrong.test/watch/test-9/ep-1", "$base/watch/test/ep-1", "$base/filter", "$base/%ZZ",
            "$base/watch/9/ep-1?next=https://elsewhere.test", "$base/watch/9/ep-1#anything",
        )) {
            assertNull(offline.detail(url))
        }
        val mismatch = AniWaveCxCatalog(base, { """{"status":"success","data":${row(77)}}""" }, postNever)
        assertNull(mismatch.detail("$base/watch/title-88/ep-1"))
        val error = AniWaveCxCatalog(base, { """{"status":"error"}""" }, { _, _ -> """{"errors":[{"message":"unavailable"}]}""" })
        assertThrows(IOException::class.java) { runBlocking { error.home(1, AniWaveCxShelf.DUBBED) } }
        assertThrows(IOException::class.java) { runBlocking { error.search("test") } }
        Unit
    }
}

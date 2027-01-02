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

    private fun row(id: Int, count: String? = "1") = """{"id":$id,"title":{"english":"Title $id"},"format":"TV"${count?.let { ",\"dubCount\":$it" }.orEmpty()}}"""

    private fun widget(tab: String, page: Int, vararg rows: String) =
        """{"status":"success","tab":"$tab","page":$page,"items":[${rows.joinToString(",")}]}"""

    private fun counted(id: Int, count: String) = row(id, count)

    @Test fun dubbedShelfExcludesZeroAndUnverifiedUnknownCountsButKeepsPositiveCounts() = runBlocking {
        val unknown = listOf("null", "\"0\"", "false", "{}", "[]", "-1", "0.0", "4294967296")
        val rows = listOf(counted(214703, "0"), counted(211877, "0"), counted(21, "1100"),
            counted(176496, "13"), row(77, null)) + unknown.mapIndexed { index, value -> counted(100 + index, value) }
        val catalog = AniWaveCxCatalog(base, { widget("updated-dub", 1, *rows.toTypedArray()) }, postNever)
        assertEquals(listOf(21, 176496),
            catalog.home(1, AniWaveCxShelf.DUBBED).cards.map { it.id })
    }

    @Test fun zeroDubCountsDoNotRemoveTitlesFromTrendingOrRecentlySubbed() = runBlocking {
        val catalog = AniWaveCxCatalog(base, { widget("", 1, counted(214703, "0")) }, postNever)
        for (shelf in listOf(AniWaveCxShelf.TRENDING, AniWaveCxShelf.UPDATED_SUB)) {
            assertEquals(listOf(214703), catalog.home(1, shelf).cards.map { it.id })
        }
    }

    @Test fun fullyFilteredDubPageContinuesToNextPageAndStillDeduplicatesAndStopsAtWraparound() = runBlocking {
        val requests = mutableListOf<Int>()
        val catalog = AniWaveCxCatalog(base, { url ->
            val page = url.substringAfterLast('=').toInt()
            requests += page
            when (page) {
                1 -> widget("updated-dub", page, counted(214703, "0"))
                2 -> widget("updated-dub", page, counted(214703, "0"), counted(21, "1100"))
                3 -> widget("updated-dub", page, counted(21, "1100"), counted(176496, "13"))
                4 -> widget("updated-dub", page, counted(214703, "0"))
                else -> error("Fetched past wraparound")
            }
        }, postNever)
        assertEquals(listOf(21), catalog.home(1, AniWaveCxShelf.DUBBED).cards.map { it.id })
        assertEquals(listOf(176496), catalog.home(2, AniWaveCxShelf.DUBBED).cards.map { it.id })
        assertTrue(catalog.home(3, AniWaveCxShelf.DUBBED).cards.isEmpty())
        assertTrue(catalog.home(1, AniWaveCxShelf.DUBBED).hasNext)
        assertFalse(catalog.home(2, AniWaveCxShelf.DUBBED).hasNext)
        assertEquals(listOf(1, 2, 3, 4), requests)
    }

    @Test fun entirelyZeroDubCatalogEndsWithoutAdvertisingAnyTitlesOrFetchingPastTheRepeat() = runBlocking {
        val requests = mutableListOf<Int>()
        val catalog = AniWaveCxCatalog(base, { url ->
            val page = url.substringAfterLast('=').toInt()
            requests += page
            check(page <= 2)
            widget("updated-dub", page, counted(214703, "0"))
        }, postNever)
        val result = catalog.home(1, AniWaveCxShelf.DUBBED)
        assertTrue(result.cards.isEmpty())
        assertFalse(result.hasNext)
        assertEquals(listOf(1, 2), requests)
    }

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

    @Test fun interleavedShelvesKeepSeparatePagesTitlesAndEndMarkers() = runBlocking {
        val requests = mutableListOf<String>()
        val catalog = AniWaveCxCatalog(base, { url ->
            val query = url.substringAfter('?')
            requests += query
            when (query) {
                "tab=trending&page=1" -> widget("trending", 1, row(21), row(20))
                "tab=updated-sub&page=1" -> widget("updated-sub", 1, row(21), row(30))
                "tab=updated-dub&page=1" -> widget("updated-dub", 1, row(21), row(40))
                "tab=updated-sub&page=2" -> widget("updated-sub", 2, row(21), row(30))
                "tab=trending&page=2" -> widget("trending", 2, row(20), row(50))
                else -> error("Unexpected widget query: $query")
            }
        }, postNever)
        assertEquals(listOf(21, 20), catalog.home(1, AniWaveCxShelf.TRENDING).cards.map { it.id })
        assertEquals(listOf(21, 30), catalog.home(1, AniWaveCxShelf.UPDATED_SUB).cards.map { it.id })
        assertEquals(listOf(21, 40), catalog.home(1, AniWaveCxShelf.DUBBED).cards.map { it.id })
        assertTrue(catalog.home(2, AniWaveCxShelf.UPDATED_SUB).cards.isEmpty())
        assertFalse(catalog.home(1, AniWaveCxShelf.UPDATED_SUB).hasNext)
        assertTrue(catalog.home(1, AniWaveCxShelf.DUBBED).hasNext)
        assertEquals(listOf(50), catalog.home(2, AniWaveCxShelf.TRENDING).cards.map { it.id })
        assertEquals(listOf("tab=trending&page=1", "tab=updated-sub&page=1", "tab=updated-dub&page=1",
            "tab=updated-sub&page=2", "tab=trending&page=2"), requests)
    }

    @Test fun upcomingPagesAreSkippedAndFailedRawPageCanRetryWithoutRestartingTheShelf() = runBlocking {
        val upcoming = """{"id":91,"title":{"english":"Announced"},"format":"TV","status":"NOT_YET_RELEASED"}"""
        val premiere = """{"id":92,"title":{"english":"Premiere"},"format":"TV","nextAiringEpisode":{"episode":1}}"""
        val requests = mutableListOf<Int>()
        val catalog = AniWaveCxCatalog(base, { url ->
            val page = url.substringAfter("$base/api/home-widget?tab=trending&page=").toInt()
            requests += page
            when (page) {
                1 -> widget("trending", 1, row(21))
                2 -> widget("trending", 2, upcoming, premiere)
                3 -> {
                    if (requests.count { it == 3 } == 1) throw IOException("Temporary outage")
                    widget("trending", 3, row(30), row(21))
                }
                4 -> widget("trending", 4, row(21))
                else -> error("Fetched past the wraparound")
            }
        }, postNever)
        assertEquals(listOf(21), catalog.home(1, AniWaveCxShelf.TRENDING).cards.map { it.id })
        assertThrows(IOException::class.java) { runBlocking { catalog.home(2, AniWaveCxShelf.TRENDING) } }
        assertTrue(catalog.home(1, AniWaveCxShelf.TRENDING).hasNext)
        assertEquals(listOf(30), catalog.home(2, AniWaveCxShelf.TRENDING).cards.map { it.id })
        assertTrue(catalog.home(3, AniWaveCxShelf.TRENDING).cards.isEmpty())
        assertFalse(catalog.home(2, AniWaveCxShelf.TRENDING).hasNext)
        assertEquals(listOf(1, 2, 3, 3, 4), requests)
    }

    @Test fun aWidgetRepeatingOnlyUnreleasedIdsEndsWithoutRequestingAnotherPage() = runBlocking {
        val requests = mutableListOf<Int>()
        val future = """{"id":91,"title":{"english":"Announced"},"format":"TV","status":"NOT_YET_RELEASED"}"""
        val catalog = AniWaveCxCatalog(base, { url ->
            val page = url.substringAfter("$base/api/home-widget?tab=trending&page=").toInt()
            requests += page
            check(page <= 2) { "Repeated an already-seen source page" }
            widget("trending", page, future)
        }, postNever)
        val result = catalog.home(1, AniWaveCxShelf.TRENDING)
        assertTrue(result.cards.isEmpty())
        assertFalse(result.hasNext)
        assertEquals(listOf(1, 2), requests)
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

    @Test fun plotFallbackIsDeferredUntilDisplayAndNeverChangesEpisodeOrCatalogIdentity() = runBlocking {
        var lookups = 0
        val catalog = AniWaveCxCatalog(base, {
            """{"status":"success","data":{"id":7,"title":{"english":"Show"},"format":"TV","episodes":[{"episodeNumber":1}]}}"""
        }, { url, body ->
            lookups++
            assertEquals("$base/api/anilist", url)
            assertEquals(7, ObjectMapper().readTree(body).at("/variables/id").intValue())
            """{"data":{"Media":{"id":7,"title":{"english":"Show"},"format":"TV","description":"A complete synopsis."}}}"""
        })
        val identity = requireNotNull(catalog.detail("$base/watch/7/ep-1"))
        assertEquals(0, lookups)
        assertNull(identity.plot)
        val displayed = catalog.withDescription(identity)
        assertEquals("A complete synopsis.", displayed.plot)
        assertEquals(identity.card, displayed.card)
        assertEquals(identity.episodes, displayed.episodes)
        assertEquals(1, lookups)
    }

    @Test fun verifiedCxDetailsExposeAniListRecommendations() = runBlocking {
        val catalog = AniWaveCxCatalog(base, {
            assertEquals("$base/api-proxy/info/7?source=anilist", it)
            """{"status":"success","data":{"id":7,"title":{"english":"Show"},"format":"TV","year":2024,
                "episodes":[{"episodeNumber":1}]}}"""
        }, { url, body ->
            assertEquals("$base/api/anilist", url)
            assertTrue(ObjectMapper().readTree(body).path("query").asText().contains("recommendations"))
            """{"data":{"Media":{"id":7,"format":"TV","title":{"english":"Show"},"description":"Plot",
                "recommendations":{"nodes":[
                  {"mediaRecommendation":{"id":8,"type":"ANIME","format":"TV","title":{"english":"Related Show"},
                    "coverImage":{"large":"https://img.test/related.jpg"},"startDate":{"year":2024}}},
                  {"mediaRecommendation":{"id":8,"type":"ANIME","format":"TV","title":{"english":"Duplicate"},
                    "coverImage":{"large":"https://img.test/duplicate.jpg"},"startDate":{"year":2024}}}
                ]}}}}"""
        })

        val detail = requireNotNull(catalog.detail("$base/watch/show-7/ep-1"))
        val displayed = catalog.withDescription(detail)

        assertEquals(listOf(8), displayed.recommendations.map { it.id })
        assertEquals("$base/watch/related-show-8/ep-1", displayed.recommendations.single().url)
        assertEquals("https://img.test/related.jpg", displayed.recommendations.single().poster)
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

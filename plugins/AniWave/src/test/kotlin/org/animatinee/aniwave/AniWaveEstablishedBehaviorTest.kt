// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Product-level paths: shelves are selected from the provider's actual advertised home page. */
class AniWaveEstablishedBehaviorTest {
    private val base = "https://aniwave.cx"
    private val headers = mapOf("User-Agent" to ANIWAVE_BROWSER_USER_AGENT,
        "Origin" to "https://strm.cx", "Referer" to "https://strm.cx/")

    private fun row(id: Int, title: String) = """{"id":$id,"title":{"english":"$title"},"format":"TV","year":2024,"dubCount":1}"""
    private fun genreUrl(genre: String, page: Int): String = if (page == 1) {
        "https://aniwave.si/series/?genre%5B%5D=$genre&status=&type=&order=update"
    } else "https://aniwave.si/series/?page=$page&genre%5B0%5D=$genre&status=&type=&order=update"

    private fun genrePage(genre: String, page: Int) = """
        <div class="postbody"><div class="listupd"><article class="bs"><div class="bsx">
          <a href="/series/$genre-$page/"><div class="tt"><h2>$genre title $page</h2></div>
          <div class="typez">Anime</div><div class="sb">SUB</div></a>
        </div></article></div>${if (page == 1) """<div class="hpage"><a class="r" href="${genreUrl(genre, 2).replace("&", "&amp;")}">Next</a></div>""" else ""}</div>
    """

    private suspend fun home(provider: AniWaveProvider, key: String, page: Int = 1) =
        provider.mainPage.singleOrNull { it.data == key }.let { shelf ->
            checkNotNull(shelf) { "Established shelf $key is no longer advertised" }
            provider.getMainPage(page, MainPageRequest(shelf.name, shelf.data, shelf.horizontalImages))
        }

    @Test fun advertisedShelvesStillReachDistinctCatalogsAndGenrePagination() = runBlocking {
        val provider = AniWaveProvider({ url ->
            when (url) {
                "$base/api/home-widget?tab=updated-dub&page=1" -> """{"status":"success","items":[${row(701, "Dub fixture")}]}"""
                "$base/api/home-widget?tab=trending&page=1" -> """{"status":"success","items":[${row(702, "Trending fixture")}]}"""
                "$base/api/home-widget?tab=updated-sub&page=1" -> """{"status":"success","items":[${row(703, "Sub fixture")}]}"""
                genreUrl("ecchi", 1) -> genrePage("ecchi", 1)
                genreUrl("ecchi", 2) -> genrePage("ecchi", 2)
                genreUrl("erotica", 1) -> genrePage("erotica", 1)
                genreUrl("erotica", 2) -> genrePage("erotica", 2)
                "https://aniwaves.stream/genre/ecchi",
                "https://aniwaves.stream/genre/ecchi?page=2",
                "https://aniwaves.stream/genre/erotica",
                "https://aniwaves.stream/genre/erotica?page=2",
                -> """<div id="list-items"></div>"""
                else -> throw AssertionError("Unexpected home request")
            }
        }, { _, _ -> throw AssertionError("Home browsing must not perform a search") })
        val first = mapOf("DUBBED" to "Dub fixture", "CX_TRENDING" to "Trending fixture", "CX_UPDATED_SUB" to "Sub fixture")
        for ((key, title) in first) {
            val card = home(provider, key).items.single().list.single()
            assertEquals(title, card.name)
            assertEquals(key == "DUBBED", card.url.endsWith("#dub"))
        }
        for ((key, genre) in mapOf("ECCHI" to "ecchi", "EROTICA" to "erotica")) {
            val firstPage = home(provider, key)
            val secondPage = home(provider, key, 2)
            assertEquals("$genre title 1", firstPage.items.single().list.single().name)
            assertEquals("$genre title 2", secondPage.items.single().list.single().name)
            assertTrue(firstPage.hasNext)
            assertFalse(secondPage.hasNext)
        }
    }

    @Test fun dubShelfStillReachesDescriptionsEpisodePreviewsVideoAndCaptionCallbacks() = runBlocking {
        val requested = mutableListOf<Triple<Int, Int, Boolean>>()
        val provider = AniWaveProvider({ url ->
            when (url) {
                "$base/api/home-widget?tab=updated-dub&page=1" -> """{"status":"success","items":[${row(701, "Dub fixture")}]}"""
                "$base/api-proxy/info/701?source=anilist" -> """{"status":"success","data":{
                    "id":701,"title":{"english":"Dub fixture"},"format":"TV","year":2024,
                    "poster":"/cover.jpg","banner":"/banner.jpg","genres":["Adventure"],"episodes":[
                    {"episodeNumber":1,"title":"First","synopsis":"First preview","thumbnail":"/one.jpg"},
                    {"episodeNumber":2,"title":"Second","synopsis":"Second preview","thumbnail":"/two.jpg"}]}}"""
                else -> throw AssertionError("Unexpected details request")
            }
        }, { url, body ->
            assertEquals("$base/api/anilist", url)
            assertEquals(701, ObjectMapper().readTree(body).at("/variables/id").asInt())
            """{"data":{"Media":{"id":701,"format":"TV","description":"A complete title description."}}}"""
        }) { id, episode, dub, _, _ ->
            requested += Triple(id, episode, dub)
            AniWaveCxOptions(
                listOf(AniWaveCxStream("https://cdn.test/video.m3u8", "Fixture", "720p", headers, "https://strm.cx/")),
                listOf(AniWaveCxSubtitle("https://cdn.test/english.vtt", "English", headers)),
            )
        }
        val card = home(provider, "DUBBED").items.single().list.single()
        val title = provider.load(card.url) as AnimeLoadResponse
        assertTrue(title.plot.orEmpty().contains("A complete title description."))
        assertEquals("$base/cover.jpg", title.posterUrl)
        assertEquals("$base/banner.jpg", title.backgroundPosterUrl)
        val episodes = title.episodes.values.flatten()
        assertEquals(listOf(1, 2), episodes.map { it.episode })
        val episode = episodes.last()
        assertEquals("Second", episode.name)
        assertEquals("Second preview", episode.description)
        assertEquals("$base/two.jpg", episode.posterUrl)
        val links = mutableListOf<ExtractorLink>()
        val captions = mutableListOf<SubtitleFile>()
        assertTrue(provider.loadLinks(episode.data, false, captions::add, links::add))
        assertEquals(listOf(Triple(701, 2, true)), requested)
        assertEquals(ExtractorLinkType.M3U8, links.single().type)
        assertEquals(720, links.single().quality)
        assertTrue(links.single().name.contains("English dub"))
        assertEquals(headers, links.single().headers)
        assertEquals("https://strm.cx/", links.single().referer)
        assertEquals("English", captions.single().lang)
        assertEquals(headers, captions.single().headers)
    }

    @Test fun establishedClassicsAndAliasesStayUsableDuringCatalogOutages() = runBlocking {
        val provider = AniWaveProvider({ throw IOException("Catalog offline") }, { _, _ -> throw IOException("Search offline") })
        val titles = home(provider, "CX_CLASSICS").items.single().list.map { it.name }.toSet()
        val required = setOf("Death Note", "Your Lie in April", "Cowboy Bebop", "Silver Spoon", "Silver Spoon Season 2", "Monster")
        assertTrue("An established classic was removed: ${required - titles}", titles.containsAll(required))
        assertEquals("Your Lie in April", provider.search("kimiuso").single().name)
        val silverSpoon = provider.search("gin no saji").map { it.name }.toSet()
        assertTrue(silverSpoon.containsAll(setOf("Silver Spoon", "Silver Spoon Season 2")))
    }
}

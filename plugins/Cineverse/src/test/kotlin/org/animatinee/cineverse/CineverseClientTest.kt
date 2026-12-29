// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.cineverse

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CineverseClientTest {
    private val retro = CineverseBrand.RETROCRUSH
    private val midnight = CineverseBrand.MIDNIGHT_PULP
    private val astro = "/details/DMR00001413/Astro-Boy-(1963)"
    private val santa = "/details/TFD00001092/Santa-Claus-Conquers-the-Martians"
    private val monster = "/details/1000000013236/Monster-Squad"
    private val cdn = "https://cdn.matchpoint.tv/test"

    // Minimal public SSR fixtures. Prose and CDN paths are replaced; field names and types
    // match the guest pages. Full site responses also contain unrelated session state.
    private fun page(item: String) = """
        <script id="__NEXT_DATA__" type="application/json">
        {"props":{"pageProps":{"itemDetailsData":$item}}}
        </script>
    """.trimIndent()

    private val astroPage get() = page("""
        {"item_id":"DMR00001413","title":"Astro Boy (1963)","type":"episodic",
         "subscriber_type":"paid","is_playback_available":true,"num_seasons":1,"num_episodes":104,
         "pub_year":"1963","genres":"Animated, Action & Adventure","rating_code":"TV-PG",
         "description":"A robot protects his friends.","small_description":"Short series summary.",
         "thumb_port_hd":"$cdn/astro-portrait.jpg","full_bg_hd":"$cdn/astro-wide.jpg",
         "paused_episode":{"item_id":"DMR00001415","series_item_id":"DMR00001413",
            "title":"The Birth of Astro Boy","type":"episode","episode":1,"season":1,
            "subscriber_type":"free","description":"A scientist builds a robot.",
            "thumbnail":"$cdn/astro-episode.jpg","duration":1583765}}
    """.trimIndent())

    private val santaPage get() = page("""
        {"item_id":"TFD00001092","title":"Santa Claus Conquers the Martians","type":"vod",
         "subscriber_type":"free","is_playback_available":true,"pub_year":"1964",
         "duration":4782278,"genres":"Action & Adventure, Comedy, Kids & Family",
         "rating_code":"TV-PG","description":"Santa travels to Mars.",
         "thumb_port_hd":"$cdn/santa-portrait.jpg","full_bg_hd":"$cdn/santa-wide.jpg",
         "thumbnail_land":"$cdn/santa-square.jpg"}
    """.trimIndent())

    @Test
    fun astroBoyKeepsItsFreeEpisodeAndUsesItsOwnPreviewImage() = runBlocking {
        val detail = requireNotNull(CineverseClient(retro) { astroPage }.lookup(retro.baseUrl + astro))
        assertTrue(detail.title.series)
        assertEquals("A robot protects his friends.", detail.description)
        assertEquals(1963, detail.year)
        assertEquals("$cdn/astro-portrait.jpg", detail.title.posterUrl)
        assertEquals("$cdn/astro-wide.jpg", detail.title.backgroundUrl)
        val episode = detail.episodes.single()
        assertEquals("DMR00001415", episode.id)
        assertEquals("The Birth of Astro Boy", episode.name)
        assertEquals(1, episode.season)
        assertEquals(1, episode.number)
        assertEquals("A scientist builds a robot.", episode.description)
        assertEquals("$cdn/astro-episode.jpg", episode.posterUrl)
        assertEquals(26, episode.durationMinutes)
    }

    @Test
    fun oneTrailingSlashIsAcceptedButDoubleTrailingSlashIsNot() = runBlocking {
        assertEquals(
            "Astro Boy (1963)",
            CineverseClient(retro) { astroPage }.lookup(retro.baseUrl + "$astro/")?.title?.name,
        )
        assertNull(CineverseClient(retro) { astroPage }.lookup(retro.baseUrl + "$astro//"))
    }

    @Test
    fun midnightMovieKeepsPortraitWideArtRatingAndRuntime() = runBlocking {
        val detail = requireNotNull(CineverseClient(midnight) { santaPage }.lookup(midnight.baseUrl + santa))
        assertFalse(detail.title.series)
        assertEquals("Santa Claus Conquers the Martians", detail.title.name)
        assertEquals("Santa travels to Mars.", detail.description)
        assertEquals(1964, detail.year)
        assertEquals(listOf("Action & Adventure", "Comedy", "Kids & Family"), detail.genres)
        assertEquals("TV-PG", detail.contentRating)
        assertEquals(79, detail.durationMinutes)
        assertEquals("$cdn/santa-portrait.jpg", detail.title.posterUrl)
        assertEquals("$cdn/santa-wide.jpg", detail.title.backgroundUrl)
        assertTrue(detail.episodes.isEmpty())
    }

    @Test
    fun monsterSquadUsesPublishedEpisodeNumberAndLeavesAbsentArtOptional() = runBlocking {
        val html = page("""
            {"item_id":"1000000013236","title":"Monster Squad","type":"episodic",
             "subscriber_type":"free","is_playback_available":true,"num_seasons":1,"num_episodes":13,
             "description":"","small_description":"Monsters become superheroes.","pub_year":"1976",
             "paused_episode":{"item_id":"1000000013296","series_item_id":"1000000013236",
                "type":"episode","title":"Queen Bee","subscriber_type":"free",
                "season":1,"episode":101,"duration":1462795}}
        """.trimIndent())
        val detail = requireNotNull(CineverseClient(midnight) { html }.lookup(midnight.baseUrl + monster))
        assertEquals("Monsters become superheroes.", detail.description)
        assertNull(detail.title.posterUrl)
        assertNull(detail.title.backgroundUrl)
        val episode = detail.episodes.single()
        assertEquals("Queen Bee", episode.name)
        assertEquals(1, episode.season)
        assertEquals(101, episode.number)
        assertEquals(24, episode.durationMinutes)
        assertNull(episode.posterUrl)
        assertNull(episode.description)
    }

    @Test
    fun missingPrimaryRenditionsCanUseTheNestedTitleArt() = runBlocking {
        val html = page("""
            {"item_id":"TFD00001092","title":"Santa Claus Conquers the Martians","type":"vod",
             "subscriber_type":"free","is_playback_available":true,
             "thumb_port_hd":"","full_bg_hd":null,
             "details":{"thumb_high":"$cdn/portrait-312x472.jpg","full_bg_hd":"$cdn/backdrop-1280x720.jpg"}}
        """.trimIndent())
        val detail = requireNotNull(CineverseClient(midnight) { html }.lookup(midnight.baseUrl + santa))
        assertEquals("$cdn/portrait-312x472.jpg", detail.title.posterUrl)
        assertEquals("$cdn/backdrop-1280x720.jpg", detail.title.backgroundUrl)
    }

    @Test
    fun sitemapCardsResolveCanonicalDetailPagesAndPreserveArtwork() = runBlocking {
        val sitemapPath = "/sitemap-movies-shows.xml"
        for ((brand, path, html) in listOf(Triple(retro, astro, astroPage), Triple(midnight, santa, santaPage))) {
            val listedHost = if (brand == retro) "https://retrocrush.tv" else brand.baseUrl
            val watch = path.replace("/details/", "/watch/")
            val sitemap = """
                <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                  <url><loc>$listedHost$watch</loc></url>
                </urlset>
            """.trimIndent()
            val pages = mapOf(brand.baseUrl to "", brand.baseUrl + sitemapPath to sitemap, brand.baseUrl + path to html)
            val result = CineverseClient(brand) { pages.getValue(it) }.shelfPage(1)
            val card = result.titles.single()
            assertEquals(brand.baseUrl + path, card.url)
            assertEquals(if (brand == retro) "$cdn/astro-portrait.jpg" else "$cdn/santa-portrait.jpg", card.posterUrl)
            assertFalse(result.hasNext)
        }
    }

    @Test
    fun aRunOfPremiumTitlesStillLeavesFreePreviewsReachableAcrossPages() = runBlocking {
        // Both live sitemaps began with consecutive subscription-only or unavailable entries.
        val count = 48
        val links = (0 until count).joinToString("") { i ->
            "<url><loc>${midnight.baseUrl}/watch/movie-$i/Title-$i</loc></url>"
        }
        val sitemap = "<urlset>$links</urlset>"
        val secondTitleLoads = AtomicInteger()
        val client = CineverseClient(midnight) { url ->
            if (url == midnight.baseUrl) {
                ""
            } else if (url.endsWith("sitemap-movies-shows.xml")) {
                sitemap
            } else {
                val number = url.substringAfterLast("Title-").toInt()
                if (number == 14) secondTitleLoads.incrementAndGet()
                val tier = if (number == 12 || number == 14) "free" else "paid"
                page("""{"item_id":"movie-$number","title":"Title $number","type":"vod","subscriber_type":"$tier"}""")
            }
        }
        val first = client.shelfPage(1)
        val found = client.search("Title 14").single()
        val second = client.shelfPage(2)
        assertEquals(listOf("Title 12"), first.titles.map { it.name })
        assertEquals(listOf("Title 14"), second.titles.map { it.name })
        assertEquals(found, second.titles.single())
        assertEquals(found, client.lookup(found.url)?.title)
        assertEquals(1, secondTitleLoads.get())
        assertTrue(first.hasNext)
        assertFalse(second.hasNext)
    }

    @Test
    fun aSuccessfulHttpPageWithMissingOrWrongTitleCannotCreateAPreview() = runBlocking {
        val url = midnight.baseUrl + santa
        for (item in listOf("null", "[]", """{"item_id":"another","title":"Other","type":"vod","subscriber_type":"free"}""")) {
            assertNull(CineverseClient(midnight) { page(item) }.lookup(url))
        }
        val midnightOnly = CineverseClient(midnight) { error("Unexpected request to $it") }
        assertNull(midnightOnly.lookup(retro.baseUrl + astro))
    }
}

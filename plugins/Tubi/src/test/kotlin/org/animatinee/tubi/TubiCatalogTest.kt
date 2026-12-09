// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.tubi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TubiCatalogTest {
    private val site = "https://tubitv.com"

    @Test
    fun movieCardsKeepTitleOrderAndStripTrackingFromBookmarks() {
        val html = """
            <a href="/movies/15/one?track=home#first" title="One &amp; Two"><img alt="One &amp; Two" src="/art/one.jpg"></a>
            <a href="/movies/15/other-slug" title="Duplicate"><img alt="Duplicate"></a>
            <a href="https://tubitv.com:443/movies/54/another"><img alt="Another title" src="https://images.example.test/two.jpg"></a>
            <a href="/movies/99/footer">Footer film link</a>
            <a href="/movies/100/no-label"><img src="/art/orphan.jpg"></a>
            <a href="/series/90/wrong-kind" title="Not a movie"><img alt="Series"></a>
        """.trimIndent()
        val cards = requireNotNull(TubiCatalog.parse(html, "$site/movies")).movies()
        assertEquals(listOf("15", "54"), cards.map { it.id })
        assertEquals("One & Two", cards[0].title)
        assertEquals("$site/movies/15/one", cards[0].url)
        assertEquals("$site/art/one.jpg", cards[0].posterUrl)
        assertEquals("Another title", cards[1].title)
        assertEquals("$site/movies/54/another", cards[1].url)
        assertEquals("https://images.example.test/two.jpg", cards[1].posterUrl)
    }

    @Test
    fun episodeCardsUseDisplayedNumbersAndHandleMissingArtwork() {
        val html = """
            <a href="/series/30/ghost-stories"><img alt="Season 1"></a>
            <a href="/tv-shows/11/first?source=series"><img alt="S01:E01 - Lost &amp; Found" src="data:image/svg+xml,placeholder"></a>
            <a href="/tv-shows/11/first#duplicate"><img alt="Duplicate"></a>
            <a href="/tv-shows/12/special"><img alt="Special" src="/art/still.jpg"><h2>Special</h2></a>
        """.trimIndent()
        val episodes = requireNotNull(TubiCatalog.parse(html, "$site/series/30/ghost-stories")).episodes()
        assertEquals(listOf("11", "12"), episodes.map { it.id })
        assertEquals("S01:E01 - Lost & Found", episodes[0].title)
        assertEquals(1, episodes[0].season)
        assertEquals(1, episodes[0].episode)
        assertNull(episodes[0].posterUrl)
        assertEquals("$site/tv-shows/11/first", episodes[0].url)
        assertEquals("$site/art/still.jpg", episodes[1].posterUrl)
        assertNull(episodes[1].season)
        assertNull(episodes[1].episode)
    }

    @Test
    fun invalidOrForeignRoutesNeverBecomeBookmarks() {
        val paths = listOf(
            "http://tubitv.com/movies/1/title", "https://tubitv.com.fake.test/movies/2/title",
            "//different.test/movies/3/title", "https://guest@tubitv.com/movies/4/title",
            "https://tubitv.com:8443/movies/5/title", "/movies/%36/title", "/movies/7/title%2fextra",
            "/other/../movies/8/title", "/movies/9/%", "/movies/10/title/more",
        )
        val html = paths.joinToString("") { """<a href="$it" title="Sample"><img alt="Sample"></a>""" }
        assertTrue(requireNotNull(TubiCatalog.parse(html, "$site/movies")).movies().isEmpty())
        assertNull(TubiCatalog.parse(html, "https://different.test/movies"))
    }

    @Test
    fun detailsReadOnlyPublishedMetadataAndIgnoreFooterOnEmptySearch() {
        val html = """
            <meta property="og:title" content="Lost &amp; Found">
            <meta property="og:description" content="Two friends meet.">
            <meta property="og:image" content="/art/details.jpg">
            <meta property="video:duration" content="1426">
            <meta property="video:tag" content="Anime">
            <h1>Oops! No Matches</h1><a href="/movies/42/sidebar">Unrelated title</a>
        """.trimIndent()
        val info = requireNotNull(TubiCatalog.parse(html, "$site/tv-shows/11/first")?.details())
        assertEquals(TubiDetails("Lost & Found", "Two friends meet.", "$site/art/details.jpg", 1426, listOf("Anime")), info)
        val search = requireNotNull(TubiCatalog.parse(html, "$site/search/Ghost%20Stories"))
        assertTrue(search.movies().isEmpty())
        assertTrue(search.episodes().isEmpty())
        assertNull(search.details())
    }
}

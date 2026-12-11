// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveCatalogTest {
    private val base = "https://aniwave.test"

    // Reduced guest HTML from the series archive, search form and title page.
    private fun card(href: String, title: String, type: String = "Anime", status: String = "Ongoing", badge: String = "Sub") = """
        <article class="bs"><div class="bsx"><a class="tip" href="$href">
        <div class="limit"><div class="typez">$type</div><div class="bt">
        <span class="epx">$status</span><span class="sb $badge">$badge</span></div>
        <img src="/art/card.jpg"></div><div class="tt tts">$title<h2>$title</h2></div>
        </a></div></article>
    """

    private fun listing(content: String, navigation: String = "") = """
        <div class="postbody"><div class="bixbox"><div class="listupd">$content</div>
        $navigation</div></div><div id="sidebar">${card("/series/unrelated/", "Unrelated")}</div>
    """

    @Test
    fun archiveShowsSeriesCardsAndOnlyAdvertisedNextPages() = runBlocking {
        val first = "$base/series/?status=&type=&order=update"
        val second = "$base/series/?page=2&status=&type=&order=update"
        val pages = mapOf(
            first to listing(
                card("/series/alpha/", "Alpha") + card("/series/alpha", "Alpha") +
                    card("/series/film/", "Film", "Movie") + card("/series/extra/", "Extra", "Special") +
                    card("/series/later/", "Later", "Movie", "Upcoming") +
                    card("https://outside.test/series/bad/", "Bad"),
                """<div class="hpage"><a class="r" href="?page=2&amp;status=&amp;type=&amp;order=update">Next</a></div>""",
            ),
            second to listing(card("/series/beta/", "Beta")),
        )
        val catalog = AniWaveCatalog(base) { pages.getValue(it) }
        val page = catalog.home(1)
        assertEquals(listOf("Alpha", "Film", "Extra"), page.cards.map { it.title })
        assertEquals(listOf(AniWaveKind.ANIME, AniWaveKind.MOVIE, AniWaveKind.OVA), page.cards.map { it.kind })
        assertEquals("$base/art/card.jpg", page.cards.first().poster)
        assertEquals(false, page.cards.first().dubbed)
        assertTrue(page.hasNext)
        assertEquals("Beta", catalog.home(2).cards.single().title)
        assertFalse(catalog.home(2).hasNext)
        assertTrue(catalog.home(0).cards.isEmpty())
    }

    @Test
    fun genreAndDubSearchFollowOnlyTheirOwnNextPage() = runBlocking {
        fun next(path: String) = """<div class="pagination"><a class="next page-numbers" href="$path">Next</a></div>"""
        val dub = card("/series/detective-dub/", "Detective (Dub)", badge = "Dub")
        val sub = card("/series/dubious/", "Dubious")
        val pages = mapOf(
            "$base/genres/mystery/" to listing(dub, next("/genres/mystery/page/2/")),
            "$base/genres/mystery/page/2/" to listing(sub, next("/genres/romance/page/3/")),
            "$base/?s=Dub" to listing(sub + dub, next("/page/2/?s=Dub")),
            "$base/page/2/?s=Dub" to listing(card("/series/other-dub/", "Other (Dub)", badge = "Dub"),
                next("/page/2/?s=Dub")),
        )
        val catalog = AniWaveCatalog(base) { pages.getValue(it) }
        assertTrue(catalog.home(1, AniWaveShelf.MYSTERY).hasNext)
        assertFalse(catalog.home(2, AniWaveShelf.MYSTERY).hasNext)
        val dubbed = catalog.home(1, AniWaveShelf.DUBBED)
        assertEquals(listOf("Detective (Dub)"), dubbed.cards.map { it.title })
        assertTrue(dubbed.hasNext)
        val last = catalog.home(2, AniWaveShelf.DUBBED)
        assertEquals("Other (Dub)", last.cards.single().title)
        assertFalse(last.hasNext)
        assertEquals(listOf("Dubious", "Detective (Dub)"), catalog.search("Dub").map { it.title })
    }

    @Test
    fun ecchiAndEroticaMergeBothFiltersAndOnlyAdvanceTheUnfinishedGenre() = runBlocking {
        val ecchi = "$base/series/?genre%5B%5D=ecchi&status=&type=&order=update"
        val erotica = "$base/series/?genre%5B%5D=erotica&status=&type=&order=update"
        val ecchi2 = "$base/series/?page=2&genre%5B0%5D=ecchi&status=&type=&order=update"
        val ecchi3 = ecchi2.replace("page=2", "page=3")
        fun next(url: String) = """<div class="hpage"><a class="r" href="${url.replace("&", "&amp;")}">Next</a></div>"""
        val shared = card("/series/both/", "Both")
        val pages = mapOf(
            ecchi to listing(card("/series/ecchi-only/", "Ecchi only") + shared, next(ecchi2)),
            erotica to listing(card("/series/erotica-only/", "Erotica only") + shared),
            ecchi2 to listing(shared, next(ecchi3)),
            ecchi3 to listing(card("/series/later/", "Later")),
        )
        val requests = mutableListOf<String>()
        val catalog = AniWaveCatalog(base) { url ->
            requests.add(url)
            pages.getValue(url)
        }
        val shelf = AniWaveShelf.ECCHI_EROTICA
        val first = catalog.home(1, shelf)
        assertEquals(listOf("Ecchi only", "Erotica only", "Both"), first.cards.map { it.title })
        assertTrue(first.hasNext)
        assertEquals(listOf(ecchi, erotica), requests)
        val second = catalog.home(2, shelf)
        assertEquals("Later", second.cards.single().title)
        assertFalse(second.hasNext)
        assertTrue(catalog.home(3, shelf).cards.isEmpty())
        assertEquals(listOf(ecchi, erotica, ecchi2, ecchi3), requests)

        val direct = AniWaveCatalog(base) { pages.getValue(it) }
        assertEquals(second, direct.home(2, shelf))
    }

    @Test
    fun mergedGenreShelfStartsBothRequestsAndKeepsPublisherOrder() = runBlocking {
        val secondStarted = CompletableDeferred<Unit>()
        val catalog = AniWaveCatalog(base) { url ->
            if ("=ecchi&" in url) {
                secondStarted.await()
                listing(card("/series/first/", "First"))
            } else {
                secondStarted.complete(Unit)
                listing(card("/series/second/", "Second"))
            }
        }
        val result = withTimeout(5_000) { catalog.home(1, AniWaveShelf.ECCHI_EROTICA) }
        assertEquals(listOf("First", "Second"), result.cards.map { it.title })
        assertFalse(result.hasNext)
    }

    @Test
    fun mergedGenreShelfRetriesAnIncompletePageAndRefreshesFromPageOne() = runBlocking {
        val shelf = AniWaveShelf.ECCHI_EROTICA
        val requests = mutableListOf<String>()
        var fail = true
        var revision = 1
        val catalog = AniWaveCatalog(base) { url ->
            requests.add(url)
            val genre = if ("=ecchi&" in url) "ecchi" else "erotica"
            val page = if ("page=2&" in url) 2 else 1
            if (page == 2 && genre == "erotica" && fail) throw IOException("Temporary failure")
            val title = "$genre-$page-$revision"
            val next = if (page == 1) {
                """<div class="hpage"><a class="r" href="${shelf.path(2, genre)}">Next</a></div>"""
            } else ""
            listing(card("/series/$title/", title), next)
        }
        assertThrows(IOException::class.java) { runBlocking { catalog.home(2, shelf) } }
        fail = false
        val latest = catalog.home(2, shelf)
        assertEquals(listOf("ecchi-2-1", "erotica-2-1"), latest.cards.map { it.title })
        assertFalse(latest.hasNext)
        val afterRetry = requests.size
        assertTrue(catalog.home(3, shelf).cards.isEmpty())
        assertEquals(latest, catalog.home(2, shelf))
        assertEquals(afterRetry, requests.size)
        assertEquals(2, requests.count { "page=2&" !in it })
        assertEquals(1, requests.count { "page=2&" in it && "=ecchi&" in it })
        assertEquals(2, requests.count { "page=2&" in it && "=erotica&" in it })

        revision++
        val refreshed = catalog.home(1, shelf)
        assertEquals(listOf("ecchi-1-2", "erotica-1-2"), refreshed.cards.map { it.title })
        assertEquals(listOf("ecchi-2-2", "erotica-2-2"), catalog.home(2, shelf).cards.map { it.title })
    }

    @Test
    fun searchEncodesTextAndDistinguishesNoMatchesFromUnexpectedHtml() = runBlocking<Unit> {
        val catalog = AniWaveCatalog(base) { url ->
            when (url) {
                "$base/?s=A+%26+B" -> listing(card("/series/ab/", "A &amp; B"))
                "$base/?s=missing" -> listing("<center><h3>Not Found</h3></center>")
                else -> error("Unexpected URL")
            }
        }
        assertEquals("A & B", catalog.search(" A & B ").single().title)
        assertTrue(catalog.search("missing").isEmpty())
        assertTrue(catalog.search(" ").isEmpty())
        assertThrows(IOException::class.java) {
            runBlocking { AniWaveCatalog(base) { "<html>Source unavailable</html>" }.home(1) }
        }
    }

    private fun episode(href: String, number: String, title: String) = """
        <li><a href="$href"><div class="epl-num">$number</div>
        <div class="epl-title">$title</div><div class="epl-date">July 1</div></a></li>
    """

    private fun details(type: String, duration: String, entries: String) = """
        <div class="postbody"><article><div class="bigcontent"><div class="thumbook"><div class="thumb">
        <img src="/art/poster.jpg"></div></div><div class="infox"><h1 class="entry-title">Sample</h1>
        <div class="spe"><span><b>Released:</b> 1999</span><span><b>Released on:</b> May 11, 2024</span>
        <span><b>Duration:</b> $duration</span><span><b>Type:</b> $type</span></div>
        <div class="genxed"><a>Action</a><a>Adventure</a></div></div></div>
        <div class="synp"><div class="entry-content"><p>First paragraph.</p><p>Second paragraph.</p></div></div>
        <div class="eplister"><ul>$entries</ul></div></article></div>
    """

    @Test
    fun detailPreservesPreviewsSourceOrderAndFractionalSpecials() = runBlocking {
        val last = episode("/sample-3-english-dubbed/", "3", "Sample Episode 3 English Dubbed")
        val fractional = episode("/sample-2.5-english-subbed/", "2.5", "Sample Episode 2.5 English Subbed")
        val first = episode("/sample-2-english-subbed/", "2", "Sample Episode 2 English Subbed")
        val html = details("Anime", "24 min.", last + fractional + first + first +
            episode("https://outside.test/ep-1/", "1", "Untrusted"))
        val catalog = AniWaveCatalog(base) { html }
        val detail = requireNotNull(catalog.detail("$base/series/sample/"))
        assertEquals("Sample", detail.card.title)
        assertEquals("$base/art/poster.jpg", detail.card.poster)
        assertEquals("First paragraph. Second paragraph.", detail.plot)
        assertEquals(1999, detail.year)
        assertEquals(24, detail.durationMinutes)
        assertEquals(listOf("Action", "Adventure"), detail.tags)
        assertEquals(listOf(2, null, 3), detail.episodes.map { it.number })
        assertEquals("Sample Episode 2.5 English Subbed", detail.episodes[1].title)
        assertEquals(listOf(false, false, true), detail.episodes.map { it.dubbed })
        assertNull(detail.card.dubbed)
        assertEquals("$base/art/poster.jpg", detail.episodes[0].poster)
        assertNull(catalog.detail("https://unrelated.test/series/sample/"))
    }

    @Test
    fun movieUsesRealWatchLinkAndNeverInventsAnEpisode() = runBlocking {
        val film = details("Movie", "1 hr. 45 min.", episode("/sample-film-episode-1/", "1", "Sample"))
        val catalog = AniWaveCatalog(base) { film }
        val detail = requireNotNull(catalog.detail("$base/series/sample-film/"))
        assertEquals(AniWaveKind.MOVIE, detail.card.kind)
        assertEquals(105, detail.durationMinutes)
        assertEquals("$base/sample-film-episode-1/", detail.episodes.single().url)
        assertNull(detail.episodes.single().dubbed)
        val upcoming = AniWaveCatalog(base) { details("Movie", "Unknown", "") }
        assertTrue(requireNotNull(upcoming.detail("$base/series/upcoming/")).episodes.isEmpty())
    }
}

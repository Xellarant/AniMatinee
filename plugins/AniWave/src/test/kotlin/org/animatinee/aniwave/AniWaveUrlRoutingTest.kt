// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.extractorApis
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveUrlRoutingTest {
    private val streamUrl = "https://aniwaves.stream/watch/example-900"
    private val cxUrl = "https://aniwave.cx/watch/example-77/ep-1"

    // Reduced public title metadata. Player URLs are decoys and must never be fetched.
    private fun publicTitle(
        id: Int = 900,
        slug: String = "example-900",
        premiered: String = "Winter 2024",
        aired: String = "Jan 1, 2024 to Mar 1, 2024",
        rows: String = episodeRow(1) + episodeRow(2),
    ) = """
        <div id="watch-page" data-id="$id" data-slug="$slug">
          <div id="w-player"><iframe src="https://player.invalid/embed"></iframe></div>
          <div id="w-episodes"><div class="episodes number">$rows</div></div>
          <div id="w-info"><div class="binfo"><div class="info">
            <h1 class="title d-title">Example</h1>
            <div class="bmeta"><div class="meta">
              <div>Type: <span>TV</span></div><div>Date aired: <span>$aired</span></div>
              <div>Premiered: <span>$premiered</span></div>
            </div></div>
          </div></div></div>
        </div><script src="https://player.invalid/player.js"></script>
    """

    private fun episodeRow(number: Int, path: String = "/watch/example-900/ep-$number") =
        """<a href="$path" data-num="$number">$number</a>"""

    private fun cxCard(id: Int = 77, title: String = "Example", year: Int = 2024, format: String = "TV") =
        """{"id":$id,"title":{"english":"$title"},"year":$year,"format":"$format"}"""

    private fun cxDetail(id: Int = 77, year: Int = 2024) = """
        {"status":"success","data":{"id":$id,"title":{"english":"Example"},"year":$year,"format":"TV",
        "episodes":[{"episodeNumber":1,"title":"First"},{"episodeNumber":2,"title":"Second"},
        {"episodeNumber":3,"title":"Third"}]}}
    """

    private fun provider(
        public: String = publicTitle(),
        candidates: String = cxCard(),
        detail: String = cxDetail(),
        resolve: suspend (Int, Int, Boolean, String, Int?) -> AniWaveCxOptions = { _, _, _, _, _ ->
            error("Unexpected player request")
        },
    ) = AniWaveProvider(
        get = { url ->
            when (url) {
                streamUrl -> public
                in streamUrlEpisodeUrls() -> public
                "https://aniwave.cx/api-proxy/info/77?source=anilist" -> detail
                else -> error("Unexpected catalog or player URL: $url")
            }
        },
        postJson = { url, _ ->
            assertEquals("https://aniwave.cx/api/anilist", url)
            """{"data":{"Page":{"media":[$candidates]}}}"""
        },
        resolveCx = resolve,
    )

    private fun streamUrlEpisodeUrls(): Set<String> =
        setOf(1, 2, 3).map { "$streamUrl/ep-$it" }.toSet()

    @Test fun equivalentHttpsUrlsKeepTheirOwnCatalogAndLocalBookmarkData() {
        assertEquals("https://aniwave.cx/watch/example-77/ep-1#dub", aniWaveUrl("HTTPS://ANIWAVE.CX:443/watch/example-77/ep-1/#dub").toString())
        assertEquals("https://aniwave.si/series/example/", aniWaveUrl("https://ANIWAVE.SI:443/series/example/").toString())
        assertEquals("$cxUrl#sub|Example", aniWaveUrl("HTTPS://ANIWAVE.BZ:443/watch/example-77/ep-1/#sub|Example").toString())
        val watch = requireNotNull(streamWatch("HTTPS://ANIWAVES.STREAM:443/watch/example-900/ep-2/#sub"))
        assertEquals(streamUrl, watch.url)
        assertEquals(900, watch.id)
        assertEquals(2, watch.number)
        assertEquals("sub", watch.edition)
        for (url in listOf(
            "http://aniwave.cx/watch/example-77/ep-1", "https://aniwave.cx:444/watch/example-77/ep-1",
            "https://guest@aniwaves.stream/watch/example-900", "https://@aniwave.cx/watch/example-77/ep-1",
            "https://aniwave.cx.invalid/watch/example-77/ep-1", "https://aniwaves.stream/watch/example-900?next=77",
            "https://aniwave.cx/a/../watch/example-77/ep-1", "https://aniwave.cx/%2e%2e/watch/example-77/ep-1",
        )) assertNull(url, aniWaveUrl(url))
        assertNull(streamWatch("$streamUrl#unknown"))
        assertNull(streamWatch("$streamUrl/ep-2.5"))
        assertNull(streamWatch("$streamUrl/ep-99999999999999999"))
    }

    @Test fun nativeServersCannotOverrideAudioSpecificSavedBookmarks() = runBlocking {
        val native = publicTitle().replace("<div id=\"w-player\">", """
            <div id="w-servers"><li data-url="https://player.invalid/sub" data-type="sub">Sub player</li></div>
            <div id="w-player">
        """.trimIndent())
        val requested = mutableListOf<Triple<Int, Int, Boolean>>()
        val provider = provider(public = native, resolve = { id, number, dub, _, _ ->
            requested += Triple(id, number, dub)
            AniWaveCxOptions(listOf(AniWaveCxStream("https://cdn.test/video.m3u8", "Fixture", "Auto")))
        })
        val detail = provider.load("$streamUrl#dub") as AnimeLoadResponse
        val episode = detail.episodes.values.flatten().first()
        assertEquals("$streamUrl/ep-1#dub", episode.data)
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(episode.data, false, {}, links::add))
        assertTrue(links.single().name.contains("English dub"))
        assertTrue(provider.loadLinks("$streamUrl/ep-2#sub", false, {}, {}))
        assertEquals(listOf(Triple(77, 1, true), Triple(77, 2, false)), requested)
    }

    @Test fun unfilteredNativeTitlesKeepTheirIndependentCatalog() = runBlocking {
        val native = publicTitle().replace("<div id=\"w-player\">", """
            <div id="w-servers"><li data-url="https://player.invalid/sub" data-type="sub">Sub player</li></div>
            <div id="w-player">
        """.trimIndent())
        val detail = provider(public = native).load(streamUrl) as AnimeLoadResponse
        assertEquals(listOf("$streamUrl/ep-1", "$streamUrl/ep-2"), detail.episodes.values.flatten().map { it.data })
    }

    @Test fun publicMetadataValidatesIdentityYearAndEveryEpisodeLink() = runBlocking<Unit> {
        val rows = episodeRow(1) + episodeRow(2) + episodeRow(2) +
            episodeRow(3, "/watch/other-900/ep-3") + episodeRow(4, "/watch/example-900/ep-5") +
            episodeRow(6, "https://other.invalid/watch/example-900/ep-6") +
            episodeRow(7, "https://guest@aniwaves.stream/watch/example-900/ep-7")
        val requests = mutableListOf<String>()
        val catalog = AniWaveStreamCatalog { url ->
            requests += url
            publicTitle(rows = rows)
        }
        val title = requireNotNull(catalog.detail(requireNotNull(streamWatch(streamUrl))))
        assertEquals("Example", title.title)
        assertEquals(2024, title.year)
        assertEquals("TV", title.format)
        assertEquals(setOf(1), title.episodes)
        assertNull(catalog.detail(requireNotNull(streamWatch("$streamUrl/ep-2"))))
        assertEquals(listOf(streamUrl, "$streamUrl/ep-2"), requests)

        val undated = AniWaveStreamCatalog { publicTitle(premiered = "?", aired = "?") }
            .detail(requireNotNull(streamWatch(streamUrl)))
        assertEquals("Example", undated?.title)
        assertNull(undated?.year)

        for (html in listOf(
            publicTitle(id = 77), publicTitle(slug = "another-900"),
            publicTitle(premiered = "Winter 2025"),
            publicTitle().replace("<span>TV</span>", "<span>Unknown</span>"), "<html>Unavailable</html>",
        )) {
            assertNull(AniWaveStreamCatalog { html }.detail(requireNotNull(streamWatch(streamUrl))))
        }
    }

    @Test fun cxDetailsAcceptDefaultHttpsPortAndTrailingSlashWithoutChangingEdition() = runBlocking<Unit> {
        val detail = provider().load("HTTPS://ANIWAVE.CX:443/watch/example-77/ep-1/#dub") as AnimeLoadResponse
        assertEquals("$cxUrl#dub", detail.url)
        assertTrue(detail.plot.orEmpty().contains("English dub"))
        assertTrue(detail.episodes.values.flatten().all { it.data.endsWith("#dub|Example") })
    }

    @Test fun streamTitleLinksUseVerifiedCxMetadataAndOnlySharedEpisodes() = runBlocking<Unit> {
        val detail = provider().load("HTTPS://ANIWAVES.STREAM:443/watch/example-900/ep-1/") as AnimeLoadResponse
        assertEquals("Example", detail.name)
        assertEquals(2024, detail.year)
        val episodes = detail.episodes.getValue(DubStatus.None)
        assertEquals(listOf(1, 2), episodes.map { it.episode })
        assertEquals("$streamUrl/ep-1", episodes.first().data)
        assertTrue(episodes.all { it.data.startsWith("https://aniwaves.stream/") })
    }

    @Test fun savedStreamEpisodesResolveTheVerifiedIdNumberAndRequestedAudio() = runBlocking<Unit> {
        val requested = mutableListOf<Triple<Int, Int, Boolean>>()
        val links = mutableListOf<ExtractorLink>()
        val provider = provider(resolve = { id, number, dub, title, mal ->
            requested += Triple(id, number, dub)
            assertEquals("Example", title)
            assertNull(mal)
            AniWaveCxOptions(listOf(AniWaveCxStream("https://aniwave.cx/api/m?k=fixture", "Fixture", "1080p")))
        })
        assertTrue(provider.loadLinks("$streamUrl/ep-2/#sub", false, { error("Unexpected captions") }, links::add))
        assertEquals(listOf(Triple(77, 2, false)), requested)
        assertEquals("https://aniwave.cx/api/m?k=fixture", links.single().url)
        assertFalse(provider.loadLinks(streamUrl, false, {}, {}))
        assertFalse(provider.loadLinks("$streamUrl/ep-2", true, {}, {}))
    }

    @Test fun streamUrlsNeverGuessFromSimilarTitlesLocalIdsOrUnverifiedYears() = runBlocking<Unit> {
        val candidates = listOf(
            cxCard(title = "Example Season 2"), cxCard(year = 2025), cxCard(format = "MOVIE"),
            cxCard() + "," + cxCard(id = 78),
        )
        for (candidate in candidates) {
            val detail = provider(candidates = candidate).load(streamUrl) as AnimeLoadResponse
            assertEquals(listOf(1, 2), detail.episodes.values.flatten().map { it.episode })
        }
        for (detail in listOf(cxDetail(id = 78), cxDetail(year = 2025))) {
            val loaded = provider(detail = detail).load(streamUrl) as AnimeLoadResponse
            assertEquals(listOf(1, 2), loaded.episodes.values.flatten().map { it.episode })
        }
        assertThrows(ErrorLoadingException::class.java) {
            runBlocking { provider().loadLinks("$streamUrl/ep-3", false, {}, {}) }
        }
        assertThrows(ErrorLoadingException::class.java) {
            runBlocking { provider(public = publicTitle(id = 77)).load(streamUrl) }
        }
    }

    @Test fun cxPlaybackUsesAnExactCrossCatalogMatchWithoutReusingNumericIds() = runBlocking<Unit> {
        val info = """{"status":"success","data":{"id":77,"title":{"english":"Example"},
            "year":2024,"format":"TV","episodes":[]}}"""
        val playerCalls = mutableListOf<String>()
        val player = object : ExtractorApi() {
            override val mainUrl = "https://playmogo.com"
            override val name = "DGHG"
            override val requiresReferer = true
            override suspend fun getUrl(
                url: String,
                referer: String?,
                subtitleCallback: (SubtitleFile) -> Unit,
                callback: (ExtractorLink) -> Unit,
            ) {
                playerCalls += url
                callback(newExtractorLink(name, name, "https://cdn.test/fallback.m3u8", ExtractorLinkType.M3U8))
            }
        }
        extractorApis += player
        try {
            fun streamSearch(title: String, type: String) = """
                <div id="list-items"><div class="item">
                  <a href="/watch/example-900"><div class="meta"><div class="right">$type</div></div></a>
                  <div class="info"><a class="name d-title" href="/watch/example-900">$title</a></div>
                </div></div>
            """.trimIndent()

            fun streamDetail(type: String, year: Int?) = """
                <div id="watch-page" data-id="900" data-slug="example-900">
                  <div id="w-info"><h1 class="title d-title">Example</h1>
                    <div class="bmeta"><div class="meta"><div>Type: <span>$type</span></div>
                      ${year?.let { "<div>Premiered: <span>$it</span></div>" }.orEmpty()}
                    </div></div>
                  </div>
                  <div id="w-episodes"><a href="/watch/example-900/ep-1" data-num="1">1</a></div>
                  <div id="w-servers"><li data-url="https://playmogo.com/e/fallback" data-type="sub">DGHG</li></div>
                </div>
            """.trimIndent()

            fun provider(candidateTitle: String, type: String = "TV", year: Int? = 2024) =
                AniWaveProvider(
                    get = { url ->
                        when (url) {
                            "https://aniwave.cx/api-proxy/info/77?source=anilist" -> info
                            "https://aniwaves.stream/search?keyword=Example" -> streamSearch(candidateTitle, type)
                            "https://aniwaves.stream/watch/example-900" -> streamDetail(type, year)
                            else -> error("Unexpected fallback request: $url")
                        }
                    },
                    postJson = { _, _ -> error("Cross-catalog fallback must not search AniWave.cx") },
                    resolveCx = { _, _, _, _, _ -> error("AniWave.cx playback is unavailable") },
                )

            val links = mutableListOf<ExtractorLink>()
            assertTrue(provider("Example").loadLinks(cxUrl, false, {}, links::add))
            assertEquals(listOf("https://cdn.test/fallback.m3u8"), links.map { it.url })
            assertEquals(listOf("https://playmogo.com/e/fallback"), playerCalls)

            assertThrows(ErrorLoadingException::class.java) {
                runBlocking {
                    provider("Example Season 2").loadLinks(cxUrl, false, {}, {})
                }
            }
            assertThrows(ErrorLoadingException::class.java) {
                runBlocking {
                    provider("Example", type = "Movie").loadLinks(cxUrl, false, {}, {})
                }
            }
            assertThrows(ErrorLoadingException::class.java) {
                runBlocking {
                    provider("Example", year = 2025).loadLinks(cxUrl, false, {}, {})
                }
            }

            // A missing year is accepted when the catalogs agree on title and
            // format; the stream site does not publish a year for every title.
            val undated = mutableListOf<ExtractorLink>()
            assertTrue(provider("Example", year = null).loadLinks(cxUrl, false, {}, undated::add))
            assertEquals(listOf("https://cdn.test/fallback.m3u8"), undated.map { it.url })
        } finally {
            extractorApis.remove(player)
        }
    }

    @Test fun sourceNumberingDoesNotTurnRecapsOrAmbiguousEpisodesIntoMatches() = runBlocking<Unit> {
        val detail = provider(detail = cxDetail().replace("\"First\"", "\"Recap\""))
            .load(streamUrl) as AnimeLoadResponse
        assertEquals(listOf(1, 2), detail.episodes.values.flatten().map { it.episode })
        assertThrows(ErrorLoadingException::class.java) {
            runBlocking { provider(detail = cxDetail().replace("\"Second\"", "\"Special\""))
                .loadLinks("$streamUrl/ep-2", false, {}, {}) }
        }
    }

    @Test fun pastedCxAndStreamUrlsSearchTheVerifiedTitleAndPreserveAudio() = runBlocking<Unit> {
        for ((source, expected) in listOf(
            "$streamUrl#sub" to "$cxUrl#sub", "$streamUrl/ep-2/#dub" to "$cxUrl#dub",
            "HTTPS://ANIWAVE.CX:443/watch/example-77/ep-1/#sub" to "$cxUrl#sub",
            "$cxUrl#dub|Example" to "$cxUrl#dub",
            "https://aniwave.bz/watch/example-77/ep-1/#sub" to "$cxUrl#sub",
        )) {
            val result = provider().search(source).single()
            assertEquals("Example", result.name)
            assertEquals(expected, result.url)
        }
        val offline = AniWaveProvider({ error("Unexpected GET") }, { _, _ -> error("Unexpected POST") })
        assertTrue(offline.search("https://aniwave.cx.invalid/watch/example-77/ep-1").isEmpty())
        assertTrue(offline.search("$streamUrl?next=77").isEmpty())
    }

    @Test fun aniListSearchUsesOnlyTheExactCatalogRecordWithoutAutocomplete() = runBlocking<Unit> {
        val requests = mutableListOf<String>()
        val provider = AniWaveProvider(
            get = { url -> requests.add(url); cxDetail() },
            postJson = { _, _ -> throw AssertionError("Unexpected autocomplete") },
        )
        for (term in listOf(" al 77 ", "AL:77", "anilist 77", "AniList: 77",
            "https://anilist.co/anime/77", "https://anilist.co/anime/77/Wrong-Title/")) {
            requests.clear()
            val result = provider.search(term).single()
            assertEquals(listOf("https://aniwave.cx/api-proxy/info/77?source=anilist"), requests)
            assertEquals("Example", result.name)
            assertEquals(cxUrl, result.url)
        }
        assertTrue(provider(detail = cxDetail(id = 78)).search("al 77").isEmpty())
    }

    @Test fun invalidAniListIdsAndForeignLinksMakeNoRequests() = runBlocking<Unit> {
        val offline = AniWaveProvider({ throw AssertionError("Unexpected GET") },
            { _, _ -> throw AssertionError("Unexpected POST") })
        for (term in listOf("al 0", "anilist:2147483648", "https://anilist.co/manga/77",
            "https://anilist.co.invalid/anime/77", "https://user@anilist.co/anime/77",
            "http://anilist.co/anime/77", "https://anilist.co/anime/77/episodes/1",
            "https://anilist.co/anime/77?other=78", "https://anilist.co/anime/77#dub")) {
            assertTrue(term, offline.search(term).isEmpty())
        }
    }

    @Test fun numbersAndNamesRemainTextSearchTerms() = runBlocking<Unit> {
        val provider = AniWaveProvider(
            get = { url ->
                if (url.startsWith("https://aniwaves.stream/search?keyword=")) {
                    """<div id="list-items"></div>"""
                } else {
                    throw AssertionError("Unexpected GET: $url")
                }
            },
            postJson = { _, _ -> """{"data":{"Page":{"media":[${cxCard()}]}}}""" },
        )
        for (term in listOf("86", "Al Capone", "Initial D")) {
            assertEquals(cxUrl, provider.search(term).single().url)
        }
    }

    @Test fun pastedSiTitleAndEpisodeUrlsStayInTheOriginalCatalog() = runBlocking<Unit> {
        val titleUrl = "https://aniwave.si/series/example/"
        val episodeUrl = "https://aniwave.si/example-episode-1-english-subbed/"
        val provider = AniWaveProvider({ url ->
            when (url) {
                titleUrl -> """<div class="postbody"><div class="bigcontent"><div class="infox">
                    <h1 class="entry-title">Example</h1><div class="spe"><span><b>Type:</b> Anime</span></div>
                    </div></div></div>"""
                episodeUrl -> """<article><div class="epheader"><h1 class="entry-title">Example Episode 1 English Subbed</h1>
                    <div class="entry-info"><a href="$titleUrl">Example</a></div></div></article>"""
                else -> error("Unexpected GET")
            }
        }, { _, _ -> error("Unexpected POST") })
        for (url in listOf("HTTPS://ANIWAVE.SI:443/series/example/", episodeUrl)) {
            assertEquals(titleUrl, provider.search(url).single().url)
        }
    }
}

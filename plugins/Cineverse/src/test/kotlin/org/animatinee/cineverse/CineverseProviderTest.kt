// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.cineverse

import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.isEpisodeBased
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CineverseProviderTest {
    private class Catalog(
        val details: List<CineverseDetails>,
        val pages: Map<Int, CineversePage> = emptyMap(),
    ) : CineverseCatalog {
        val requested = mutableListOf<String>()
        val queries = mutableListOf<String>()

        override suspend fun shelfPage(page: Int) =
            pages[page] ?: CineversePage(if (page == 1) details.map { it.title } else emptyList(), false)

        override suspend fun search(query: String): List<CineverseTitle> {
            queries.add(query)
            return details.map { it.title }.filter { it.name.contains(query, ignoreCase = true) }
        }

        override suspend fun lookup(detailUrl: String): CineverseDetails? {
            requested.add(detailUrl)
            return details.find { it.title.url == detailUrl }
        }
    }

    private fun request(provider: CineverseProvider) = provider.mainPage.first().let {
        MainPageRequest(it.name, it.data, it.horizontalImages)
    }

    private val poster = "https://art.example/poster.jpg"
    private val hero = "https://art.example/banner.jpg"
    private val still = "https://art.example/episode.jpg"

    @Test
    fun bothProvidersExposeCardsAndLoadPreviewMetadataFromTheirNativeBookmarks() = runBlocking {
        for (brand in CineverseBrand.entries) {
            val series = brand == CineverseBrand.RETROCRUSH
            val url = "${brand.baseUrl}/details/fixture-123/sample-title"
            val title = CineverseTitle(url, "Sample Title", series, poster, hero, anime = series)
            val details = CineverseDetails(
                title, "Sample synopsis", 1974, 81, listOf("Adventure", "Drama"), "PG",
            )
            val catalog = Catalog(listOf(details))
            val provider = CineverseProvider(brand, catalog)
            assertTrue(provider.usesWebView)
            val shelf = provider.getMainPage(1, request(provider)).items.single()
            assertEquals("Catalog preview (website playback)", shelf.name)
            val home = shelf.list.single()
            val search = provider.search("  saMPle ").single()
            assertEquals(listOf("saMPle"), catalog.queries)
            val type = if (series) TvType.Anime else TvType.Movie
            for (card in listOf(home, search)) {
                assertEquals(brand.displayName, card.apiName)
                assertEquals(title.name, card.name)
                assertEquals(url, card.url)
                assertEquals(poster, card.posterUrl)
                assertEquals(type, card.type)
            }
            assertTrue(catalog.requested.isEmpty())
            val loaded = provider.load(home.url)
            assertEquals(listOf(url), catalog.requested)
            assertEquals(type, loaded.type)
            assertEquals(url, loaded.url)
            assertEquals(poster, loaded.posterUrl)
            assertEquals(hero, loaded.backgroundPosterUrl)
            assertEquals(details.description, loaded.plot)
            assertEquals(details.year, loaded.year)
            assertEquals(details.durationMinutes, loaded.duration)
            assertEquals(details.genres, loaded.tags)
            assertEquals(details.contentRating, loaded.contentRating)
            if (!series) {
                assertEquals(
                    "${brand.baseUrl}/watch/fixture-123/sample-title?vod_type=",
                    (loaded as MovieLoadResponse).dataUrl,
                )
            }
        }
    }

    @Test
    fun episodesExposeTheirOwnPreviewAndFallBackToTitleArtWhenTheStillIsMissing() = runBlocking {
        for (brand in CineverseBrand.entries) {
            val url = "${brand.baseUrl}/details/series-id/sample-series"
            val anime = brand == CineverseBrand.RETROCRUSH
            val title = CineverseTitle(url, "Sample Series", series = true, backgroundUrl = hero, anime = anime)
            val episodes = listOf(
                CineverseEpisode("e6", "An episode", 2, 6, "Episode synopsis", still, 25),
                CineverseEpisode("e7", "Another episode", 2, 7),
            )
            val provider = CineverseProvider(brand, Catalog(listOf(CineverseDetails(title, episodes = episodes))))
            assertEquals(hero, provider.search("Sample").single().posterUrl)
            val loaded = provider.load(url) as TvSeriesLoadResponse
            // CloudStream 4.9.1's ResultViewModel2 selects the series branch by response class.
            // getLatestEpisodes uses the same unlabelled dub group for subscriptions and bookmarks.
            assertTrue(loaded.isEpisodeBased())
            assertEquals(if (anime) TvType.Anime else TvType.TvSeries, loaded.type)
            assertEquals(mapOf(DubStatus.None to 7), loaded.getLatestEpisodes())
            assertEquals(hero, loaded.posterUrl)
            val first = loaded.episodes.first()
            assertEquals("An episode", first.name)
            assertEquals(2, first.season)
            assertEquals(6, first.episode)
            assertEquals("Episode synopsis", first.description)
            assertEquals(still, first.posterUrl)
            assertEquals(25, first.runTime)
            assertEquals("${brand.baseUrl}/watch/e6/An-episode?vod_type=", first.data)
            val second = loaded.episodes.last()
            assertEquals(hero, second.posterUrl)
            assertNull(second.description)
            assertNull(second.runTime)
        }
    }

    @Test
    fun missingOptionalMetadataKeepsTheMovieInTheCatalog() = runBlocking {
        val brand = CineverseBrand.RETROCRUSH
        val url = "${brand.baseUrl}/details/movie-id/sample-movie"
        val title = CineverseTitle(url, "Sample Movie", series = false, anime = true)
        val provider = CineverseProvider(brand, Catalog(listOf(CineverseDetails(title))))
        val card = provider.getMainPage(1, request(provider)).items.single().list.single()
        assertNull(card.posterUrl)
        assertEquals(TvType.AnimeMovie, card.type)
        val loaded = provider.load(card.url)
        assertNull(loaded.plot)
        assertNull(loaded.posterUrl)
        assertNull(loaded.backgroundPosterUrl)
    }

    @Test
    fun searchReachesTitlesBeyondAnEmptyFirstPageAndPaginationPreservesTheNextPage() = runBlocking {
        val brand = CineverseBrand.MIDNIGHT_PULP
        val title = CineverseTitle("${brand.baseUrl}/details/movie-id/second-page", "Second Page", false)
        val catalog = Catalog(
            listOf(CineverseDetails(title)),
            mapOf(1 to CineversePage(emptyList(), true), 2 to CineversePage(listOf(title, title), false)),
        )
        val provider = CineverseProvider(brand, catalog)
        val first = provider.getMainPage(1, request(provider))
        assertTrue(first.items.single().list.isEmpty())
        assertEquals(true, first.hasNext)
        val second = provider.getMainPage(2, request(provider))
        assertEquals(title.url, second.items.single().list.single().url)
        assertEquals(false, second.hasNext)
        assertEquals(title.url, provider.search("Second").single().url)
        assertTrue(provider.search(" ").isEmpty())
        assertEquals(listOf("Second"), catalog.queries)
    }

    @Test
    fun missingCatalogFailsWithProviderErrorsAndForeignBookmarksStayLocal() {
        val brand = CineverseBrand.MIDNIGHT_PULP
        val catalog = Catalog(emptyList())
        val provider = CineverseProvider(brand, catalog)
        assertThrows(ErrorLoadingException::class.java) { runBlocking { provider.getMainPage(1, request(provider)) } }
        val path = "/details/fixture-id/missing"
        assertThrows(ErrorLoadingException::class.java) { runBlocking { provider.load(CineverseBrand.RETROCRUSH.baseUrl + path) } }
        assertTrue(catalog.requested.isEmpty())
        val url = brand.baseUrl + path
        assertThrows(ErrorLoadingException::class.java) { runBlocking { provider.load(url) } }
        assertEquals(listOf(url), catalog.requested)
    }

    @Test
    fun playbackFromASavedMovieOrEpisodeExplainsWhereToWatch() {
        for (brand in CineverseBrand.entries) {
            val catalog = Catalog(emptyList())
            val provider = CineverseProvider(brand, catalog)
            val titleUrl = "${brand.baseUrl}/details/sample-id/sample-title"
            for (data in listOf(titleUrl, "$titleUrl#episode=episode-id")) {
                val failure = assertThrows(ErrorLoadingException::class.java) {
                    runBlocking { provider.loadLinks(data, false, { error("Unexpected subtitle") }, { error("Unexpected stream") }) }
                }
                assertTrue(failure.message.orEmpty().contains("embedded WebView"))
            }
            assertTrue(catalog.requested.isEmpty())
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AniWaveCatalogFallbackTest {
    private val origin = "https://aniwave.cx"
    private val id = 214703
    private val watch = "$origin/watch/ghost-meets-gal-$id/ep-1#dub"
    private val mapper = ObjectMapper()
    private val now = 1_800_000_000_000L
    private fun aired(number: Int, at: Long = 1_788_562_800) = """{"episode":$number,"airingAt":$at}"""
    private fun metadata(mediaId: Int = id, records: String = aired(1), next: Boolean = false) = """
        {"data":{"Media":{"id":$mediaId,"title":{"english":"Ghost Meets Gal!"},"format":"TV_SHORT",
        "status":"FINISHED","episodes":999,"duration":2,"startDate":{"year":2026},
        "coverImage":{"large":"https://img.test/ghost.jpg"},"description":"Recovered title description.",
        "genres":["Comedy"],"averageScore":58,
        "airingSchedule":{"pageInfo":{"hasNextPage":$next},"nodes":[$records]}}}}
    """.trimIndent()
    private fun missing(status: Int = 404) = AniWaveRequestException(AniWaveFailure.at(AniWaveStage.CATALOG,
        "https://aniwave.bz/api-proxy/info/$id?source=anilist&token=private", AniWaveProblem.HTTP, status))

    @Test fun missingCatalogRecoversExactTitleAndOnlyUnambiguousAiredRecords() = runBlocking {
        val catalog = AniWaveCxCatalog(origin, { throw missing() }) { url, body ->
            assertEquals("$origin/api/anilist", url)
            assertEquals(id, mapper.readTree(body).at("/variables/id").asInt())
            metadata(records = listOf(aired(1), aired(1), aired(2), aired(2, 1_788_649_200),
                aired(3, 4_000_000_000), """{"episode":4,"airingAt":0}""").joinToString(","))
        }
        val detail = checkNotNull(catalog.detail(watch))
        assertEquals(id, detail.card.id)
        assertEquals("Ghost Meets Gal!", detail.card.title)
        assertEquals("$origin/watch/ghost-meets-gal-$id/ep-1", detail.card.url)
        assertEquals(listOf(1), detail.episodes.map { it.number })
        assertEquals("https://img.test/ghost.jpg", detail.card.poster)
        assertEquals(5.8, checkNotNull(detail.rating), 0.001)
        assertTrue(detail.catalogFallbackNotice.orEmpty().contains("AniList"))
    }

    @Test fun declaredEpisodeTotalNeverFabricatesAnEpisodeList() = runBlocking {
        val detail = AniWaveCatalogFallback(origin, { _, _ -> metadata(records = "") }, { now }).detail(id)
        assertTrue(detail.episodes.isEmpty())
        assertTrue(detail.catalogFallbackNotice.orEmpty().contains("no aired episode records"))
    }

    @Test fun upcomingMetadataCannotPublishAiredEpisodes() = runBlocking {
        val json = metadata().replace("FINISHED", "NOT_YET_RELEASED")
        assertTrue(AniWaveCatalogFallback(origin, { _, _ -> json }, { now }).detail(id).episodes.isEmpty())
    }

    @Test fun aDifferentMetadataIdCannotReplaceTheMissingTitle() = runBlocking {
        val catalog = AniWaveCxCatalog(origin, { throw missing() }) { _, _ -> metadata(mediaId = 21) }
        val error = assertThrows(AniWaveRequestException::class.java) { runBlocking { catalog.detail(watch) } }
        assertEquals(AniWaveProblem.METADATA_ID, error.failure.problem)
        assertEquals(AniWaveProblem.CATALOG_MISSING, error.failures.first().problem)
    }

    @Test fun onlyMissingCatalogResponsesInvokeRecovery() = runBlocking {
        for (status in listOf(401, 403, 429, 500, 503)) {
            var posts = 0
            val original = missing(status)
            val catalog = AniWaveCxCatalog(origin, { throw original }) { _, _ -> posts++; metadata() }
            val error = assertThrows(AniWaveRequestException::class.java) { runBlocking { catalog.detail(watch) } }
            assertSame(original, error)
            assertEquals(0, posts)
        }
    }

    @Test fun recoveryFailureExplainsMissingDataAndRetainsSanitizedEndpointReasons() = runBlocking {
        val catalog = AniWaveCxCatalog(origin, { throw missing() }) { _, _ ->
            throw AniWaveRequestException(AniWaveFailure.at(AniWaveStage.CATALOG, "https://graphql.anilist.co/private",
                AniWaveProblem.HTTP, 403), listOf(AniWaveFailure.at(AniWaveStage.CATALOG,
                "https://aniwave.bz/api/anilist?token=secret", AniWaveProblem.HTTP, 429)))
        }
        val error = assertThrows(AniWaveRequestException::class.java) { runBlocking { catalog.detail(watch) } }
        assertEquals(listOf(404, 429, 403), error.failures.map { it.status })
        assertTrue(error.message.orEmpty().contains("title/episode details unavailable"))
        assertTrue(error.message.orEmpty().contains("title metadata"))
        assertFalse(error.message.orEmpty().contains("token"))
        assertFalse(error.message.orEmpty().contains("/private"))
        assertNull(error.cause)
    }

    @Test fun malformedAndGraphqlErrorBodiesAreNotUsedOrLeaked() = runBlocking {
        for (body in listOf("private malformed response", """{"errors":[{"message":"private-secret"}]}""")) {
            val fallback = AniWaveCatalogFallback(origin, { _, _ -> body })
            val error = assertThrows(AniWaveRequestException::class.java) { runBlocking { fallback.detail(id) } }
            assertFalse(error.message.orEmpty().contains("private"))
            assertEquals(AniWaveStage.METADATA, error.failure.stage)
        }
    }

    @Test fun paginatedAiredRecordsAreBoundedAndPartialListsAreLabeled() = runBlocking {
        val pages = mutableListOf<Int>()
        val fallback = AniWaveCatalogFallback(origin, { _, body ->
            val page = mapper.readTree(body).at("/variables/page").asInt()
            pages += page
            metadata(records = aired(page), next = true)
        }, { now })
        val detail = fallback.detail(id)
        assertEquals(listOf(1, 2, 3, 4), pages)
        assertEquals(pages, detail.episodes.map { it.number })
        assertTrue(detail.catalogFallbackNotice.orEmpty().contains("more may exist"))
    }

    @Test fun simultaneousLookupsShareRecentMetadataAndExpire() = runBlocking {
        var elapsed = 0L
        var posts = 0
        val fallback = AniWaveCatalogFallback(origin, { _, _ -> posts++; kotlinx.coroutines.delay(20); metadata() }, { now }, { elapsed })
        coroutineScope { listOf(async { fallback.detail(id) }, async { fallback.detail(id) }).awaitAll() }
        assertEquals(1, posts)
        elapsed = 15 * 60 * 1000
        fallback.detail(id)
        assertEquals(2, posts)
    }

    @Test fun cancellationPropagatesAndReleasesTheRecoveryGate() = runBlocking {
        var cancel = true
        val fallback = AniWaveCatalogFallback(origin, { _, _ ->
            if (cancel) throw CancellationException("cancel")
            metadata()
        })
        assertThrows(CancellationException::class.java) { runBlocking { fallback.detail(id) } }
        cancel = false
        assertEquals(id, fallback.detail(id).card.id)
    }

    @Test fun providerLoadsRecoveredEpisodesAndPreservesRequestedEnglishDub() = runBlocking {
        val requested = mutableListOf<Triple<Int, Int, Boolean>>()
        val provider = AniWaveProvider({ throw missing() }, { _, _ -> metadata() }, resolveCx = { mediaId, episode, dub, _, _ ->
            requested += Triple(mediaId, episode, dub)
            AniWaveCxOptions(listOf(AniWaveCxStream("https://cdn.test/video.m3u8", "Fixture", "Auto")))
        })
        val detail = provider.load(watch) as AnimeLoadResponse
        assertTrue(detail.plot.orEmpty().contains("Showing aired episode records from AniList"))
        assertTrue(detail.plot.orEmpty().contains("English dub availability is checked"))
        val episode = detail.episodes.values.flatten().single()
        assertEquals(1, episode.episode)
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(episode.data, false, { _: SubtitleFile -> }, links::add))
        assertEquals(listOf(Triple(id, 1, true)), requested)
        assertTrue(links.single().name.contains("English dub"))
    }

    @Test fun missingPlayerFrameExplainsRequestedDubWithoutClaimingAudioDoesNotExist() {
        val failure = AniWaveFailure.at(AniWaveStage.FRAME, "https://strm.cx/private?secret=x", AniWaveProblem.HTTP, 404)
        val provider = AniWaveProvider({ error("No additional catalog") }, { _, _ -> error("No search") }, resolveCx = { _, _, _, _, _ ->
            AniWaveCxOptions(failures = listOf(failure,
                AniWaveFailure.at(AniWaveStage.PLAYER, origin, AniWaveProblem.NO_SOURCES)))
        })
        val error = assertThrows(com.lagradost.cloudstream3.ErrorLoadingException::class.java) {
            runBlocking { provider.loadLinks(watch, false, {}, {}) }
        }
        assertTrue(error.message.orEmpty().contains("could not load English-dub video for episode 1"))
        assertTrue(error.message.orEmpty().contains("strm.cx; HTTP 404"))
        assertFalse(error.message.orEmpty().contains("secret"))
        assertFalse(error.message.orEmpty().contains("No English dub is available"))
    }
}

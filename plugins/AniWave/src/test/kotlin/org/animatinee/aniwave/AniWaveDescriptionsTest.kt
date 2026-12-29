// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AniWaveDescriptionsTest {
    private val mapper = ObjectMapper()
    private fun record(
        id: Int, plot: String?, relations: String = "", format: String = "TV", recommendations: String = "",
    ) = """{"id":$id,"format":"$format","title":{"english":"Series $id"},"description":${mapper.writeValueAsString(plot)},
        "relations":{"edges":[$relations]},"recommendations":{"nodes":[$recommendations]}}"""
    private fun parent(id: Int, type: String = "PREQUEL", format: String = "TV") =
        """{"relationType":"$type","node":{"id":$id,"type":"ANIME","format":"$format"}}"""
    private fun recommendation(
        id: Int, title: String? = "Recommendation $id", type: String = "ANIME", format: String = "TV",
        poster: String? = "https://img.test/$id.jpg", year: Int? = 2024,
    ): String {
        val titleJson = title?.let(mapper::writeValueAsString) ?: "null"
        val posterJson = poster?.let(mapper::writeValueAsString) ?: "null"
        val yearJson = year?.toString() ?: "null"
        return """{"mediaRecommendation":{"id":$id,"type":"$type","format":"$format",
            "title":{"english":$titleJson},"coverImage":{"extraLarge":$posterJson},"startDate":{"year":$yearJson}}}"""
    }
    private fun resolver(records: Map<Int, String>, requests: MutableList<Int> = mutableListOf()) =
        AniWaveDescriptions("https://aniwave.cx") { url, body ->
            assertEquals("https://aniwave.cx/api/anilist", url)
            val id = mapper.readTree(body).at("/variables/id").intValue()
            requests += id
            """{"data":{"Media":${records.getValue(id)}}}"""
        }

    @Test fun recommendationsAreValidatedDeduplicatedExcludedAndBounded() = runBlocking {
        val rows = listOf(
            recommendation(7, "Current title"),
            recommendation(8, "A Movie", format = "MOVIE"),
            recommendation(8, "A Movie duplicate"),
            recommendation(9, "A Manga", type = "MANGA"),
            recommendation(10, "A Music Video", format = "MUSIC"),
            recommendation(11, null),
            recommendation(12, "Unsafe poster", poster = "http://img.test/unsafe.jpg"),
            recommendation(13), recommendation(14), recommendation(15), recommendation(16),
            recommendation(17), recommendation(18), recommendation(19),
        )
        val detail = AniWaveCxDetail(
            AniWaveCxCard(7, "Current title", "https://aniwave.cx/watch/current-title-7/ep-1", null, "TV", 2024, listOf("Current title")),
            null, null, 2024, emptyList(), null, emptyList(),
        )
        val enriched = resolver(
            mapOf(7 to record(7, "Plot", recommendations = rows.joinToString(","))),
        ).enrich(detail)

        assertEquals(listOf(8, 12, 13, 14, 15, 16, 17, 18), enriched.recommendations.map { it.id })
        assertEquals("https://aniwave.cx/watch/a-movie-8/ep-1", enriched.recommendations.first().url)
        assertEquals(null, enriched.recommendations[1].poster)
        assertTrue(enriched.recommendations.all { it.url.startsWith("https://aniwave.cx/watch/") })
    }

    @Test fun recommendationMetadataOutagePreservesExistingRecommendations() = runBlocking {
        val existing = AniWaveCxCard(
            8, "Existing", "https://aniwave.cx/watch/existing-8/ep-1", null, "TV", 2024, listOf("Existing"),
        )
        val detail = AniWaveCxDetail(
            AniWaveCxCard(7, "Current", "https://aniwave.cx/watch/current-7/ep-1", null, "TV", 2024, listOf("Current")),
            "Existing plot", null, 2024, emptyList(), null, emptyList(), recommendations = listOf(existing),
        )
        val descriptions = AniWaveDescriptions("https://aniwave.cx") { _, _ -> throw IOException("offline") }

        assertEquals(listOf(existing), descriptions.enrich(detail).recommendations)
        assertEquals(listOf(existing), descriptions.recommendations(detail))
    }

    @Test fun emptyRecommendationMetadataPreservesExistingRecommendations() = runBlocking {
        val existing = AniWaveCxCard(
            8, "Existing", "https://aniwave.cx/watch/existing-8/ep-1", null, "TV", 2024, listOf("Existing"),
        )
        val detail = AniWaveCxDetail(
            AniWaveCxCard(7, "Current", "https://aniwave.cx/watch/current-7/ep-1", null, "TV", 2024, listOf("Current")),
            "Existing plot", null, 2024, emptyList(), null, emptyList(), recommendations = listOf(existing),
        )
        val descriptions = resolver(
            mapOf(7 to record(7, "Plot", recommendations = "")),
        )

        assertEquals(listOf(existing), descriptions.enrich(detail).recommendations)
        assertEquals(listOf(existing), descriptions.recommendations(detail))
    }

    @Test fun completePublisherPlotNeedsNoAdditionalRequest() = runBlocking {
        val descriptions = AniWaveDescriptions("https://aniwave.cx") { _, _ -> error("Unexpected request") }
        assertEquals("A full publisher synopsis.", descriptions.resolve(7, "A full publisher synopsis."))
    }

    @Test fun missingBlankAndPlaceholderPlotsUseTheExactCatalogIdAndCleanHtml() = runBlocking {
        for (original in listOf(null, " ", "No plot found", "No synopsis available.")) {
            val requests = mutableListOf<Int>()
            val descriptions = resolver(mapOf(7 to record(7, "<p>Friends &amp; rivals.</p>")), requests)
            assertEquals("Friends & rivals.", descriptions.resolve(7, original))
            assertEquals(listOf(7), requests)
        }
    }

    @Test fun aWrongCatalogIdOrMetadataOutageCannotSupplyAnotherTitlesPlot() = runBlocking {
        assertNull(resolver(mapOf(7 to record(8, "Wrong title"))).resolve(7, null))
        val unavailable = AniWaveDescriptions("https://aniwave.cx") { _, _ -> throw IOException("Unavailable") }
        assertNull(unavailable.resolve(7, null))
        assertEquals("Second season of Series.", unavailable.resolve(7, "Second season of Series."))
    }

    @Test fun fullMetadataReplacesASeasonStubWithoutFetchingRelations() = runBlocking {
        val requests = mutableListOf<Int>()
        val descriptions = resolver(mapOf(7 to record(7, "A proper series synopsis.", parent(6))), requests)
        assertEquals("A proper series synopsis.", descriptions.resolve(7, "Second season of Series."))
        assertEquals(listOf(7), requests)
    }

    @Test fun sequelNoteIsKeptWithBackgroundFromItsExplicitPrequel() = runBlocking {
        val descriptions = resolver(mapOf(
            7 to record(7, "The second season of Series.", parent(6)),
            6 to record(6, "A proper first-season synopsis."),
        ))
        assertEquals("The second season of Series.\n\nSeries background (Series 6):\nA proper first-season synopsis.",
            descriptions.resolve(7, "Second season of Series."))
    }

    @Test fun sequelTraversalIsBoundedAndNeverFollowsASequelSideStoryOrCycle() = runBlocking {
        val requests = mutableListOf<Int>()
        val descriptions = resolver(mapOf(
            7 to record(7, "Third season of Series.", parent(6)),
            6 to record(6, "Second season of Series.", parent(5)),
            5 to record(5, "An original story."),
        ), requests)
        assertEquals("Third season of Series.\n\nSeries background (Series 5):\nAn original story.",
            descriptions.resolve(7, "Third season of Series."))
        assertEquals(listOf(7, 6, 5), requests)
        for (relations in listOf(parent(8, "SEQUEL"), parent(8, "SIDE_STORY"), parent(7), parent(8) + "," + parent(9))) {
            val seen = mutableListOf<Int>()
            assertEquals("Second season of Series.", resolver(mapOf(7 to record(7, "Second season of Series.", relations)), seen)
                .resolve(7, "Second season of Series."))
            assertEquals(listOf(7), seen)
        }
    }

    @Test fun successfulMetadataIsCachedButMissingSourceTextIsNeverInvented() = runBlocking {
        val requests = mutableListOf<Int>()
        val descriptions = resolver(mapOf(7 to record(7, null)), requests)
        assertNull(descriptions.resolve(7, null))
        assertNull(descriptions.resolve(7, null))
        assertEquals(listOf(7), requests)
    }

    @Test fun optionalMetadataDoesNotSwallowCancellation() {
        assertThrows(CancellationException::class.java) {
            runBlocking { AniWaveDescriptions("https://aniwave.cx") { _, _ -> throw CancellationException("closed") }.resolve(7, null) }
        }
    }

    @Test fun concurrentLoadsShareOneValidatedMetadataRequest() = runBlocking {
        var calls = 0
        val descriptions = AniWaveDescriptions("https://aniwave.cx") { _, _ ->
            calls++
            yield()
            """{"data":{"Media":${record(7, "A validated synopsis.")}}}"""
        }
        val plots = coroutineScope { (1..12).map { async { descriptions.resolve(7, null) } }.awaitAll() }
        assertEquals(List(12) { "A validated synopsis." }, plots)
        assertEquals(1, calls)
    }

    @Test fun temporaryOutagesKeepRecentPlotsWithoutExtendingTheirMaximumAge() = runBlocking {
        var now = 0L
        var calls = 0
        val descriptions = AniWaveDescriptions("https://aniwave.cx", clock = { now }) { _, _ ->
            calls++
            if (calls > 1) throw IOException("private token=secret")
            """{"data":{"Media":${record(7, "A validated synopsis.")}}}"""
        }
        assertEquals("A validated synopsis.", descriptions.resolve(7, null))
        now = 16 * 60_000L
        assertEquals("A validated synopsis.", descriptions.resolve(7, null))
        now++
        assertEquals("A validated synopsis.", descriptions.resolve(7, null))
        assertEquals(2, calls)
        assertEquals(AniWaveStage.METADATA, descriptions.diagnostics().single().stage)
        assertEquals(AniWaveProblem.CONNECTION, descriptions.diagnostics().single().problem)
        now = 24 * 60 * 60_000L + 1
        assertNull(descriptions.resolve(7, null))
        assertEquals(3, calls)
    }

    @Test fun aColdRateLimitedLookupIsNotInventedOrRepeatedBeforeReset() = runBlocking {
        var now = 0L
        var calls = 0
        val descriptions = AniWaveDescriptions("https://aniwave.cx", clock = { now }) { url, _ ->
            calls++
            if (now < 120_000) throw AniWaveRequestException(AniWaveFailure.at(
                AniWaveStage.CATALOG, url, AniWaveProblem.HTTP, 429, retrySeconds = 120))
            """{"data":{"Media":${record(7, "Recovered synopsis.")}}}"""
        }
        assertNull(descriptions.resolve(7, null))
        now = 119_999
        assertNull(descriptions.resolve(7, null))
        assertEquals(1, calls)
        now = 120_000
        assertEquals("Recovered synopsis.", descriptions.resolve(7, null))
        assertEquals(2, calls)
        assertEquals(emptyList<AniWaveFailure>(), descriptions.diagnostics())
    }

    @Test fun identityMismatchCannotBeHiddenByAnOldPlotOrTheFailureCooldown() = runBlocking {
        var now = 0L
        var calls = 0
        val descriptions = AniWaveDescriptions("https://aniwave.cx", clock = { now }) { _, _ ->
            calls++
            """{"data":{"Media":${record(if (calls == 1) 7 else 8, "A validated synopsis.")}}}"""
        }
        assertEquals("A validated synopsis.", descriptions.resolve(7, null))
        now = 16 * 60_000L
        assertNull(descriptions.resolve(7, null))
        assertNull(descriptions.resolve(7, null))
        assertEquals(2, calls)
        assertEquals(AniWaveProblem.METADATA_ID, descriptions.diagnostics().single().problem)
    }

    @Test fun fallbackDiagnosticsKeepBothEndpointsButDiscardUntrustedResponseText() = runBlocking {
        val proxy = AniWaveFailure.at(AniWaveStage.CATALOG, "https://aniwave.cx/api/anilist?token=secret",
            AniWaveProblem.HTTP, 429, retrySeconds = 60)
        val upstream = AniWaveFailure.at(AniWaveStage.CATALOG, "https://graphql.anilist.co/private",
            AniWaveProblem.HTTP, 403, AniWaveResponseHint.HTML_ERROR)
        val descriptions = AniWaveDescriptions("https://aniwave.cx") { _, _ ->
            throw AniWaveRequestException(upstream, listOf(proxy))
        }
        assertNull(descriptions.resolve(7, null))
        assertEquals(listOf(429, 403), descriptions.diagnostics().map { it.status })
        org.junit.Assert.assertFalse(descriptions.diagnostics().joinToString { it.message }.contains("secret"))
        org.junit.Assert.assertFalse(descriptions.diagnostics().joinToString { it.message }.contains("private"))
    }

    @Test fun cancellationDoesNotCreateANegativeCacheOrLeaveTheRequestLocked() = runBlocking {
        var calls = 0
        val descriptions = AniWaveDescriptions("https://aniwave.cx") { _, _ ->
            calls++
            if (calls == 1) throw CancellationException("cancelled")
            """{"data":{"Media":${record(7, "Recovered synopsis.")}}}"""
        }
        try { descriptions.resolve(7, null); org.junit.Assert.fail("Expected cancellation") }
        catch (_: CancellationException) { }
        assertEquals("Recovered synopsis.", descriptions.resolve(7, null))
        assertEquals(2, calls)
    }

    @Test fun aGraphqlErrorInAnHttpSuccessIsReportedWithoutUsingItsMessageAsPlot() = runBlocking {
        val descriptions = AniWaveDescriptions("https://aniwave.cx") { _, _ ->
            """{"data":null,"errors":[{"message":"temporarily disabled token=secret"}]}"""
        }
        assertNull(descriptions.resolve(7, null))
        assertEquals(AniWaveResponseHint.SERVICE_DISABLED, descriptions.diagnostics().single().hint)
        assertEquals(AniWaveProblem.METADATA_MISSING, descriptions.diagnostics().single().problem)
        org.junit.Assert.assertFalse(descriptions.diagnostics().single().message.contains("secret"))
    }

    @Test fun aTemporaryGraphqlShutdownAlsoPreservesRecentValidatedText() = runBlocking {
        var now = 0L
        val descriptions = AniWaveDescriptions("https://aniwave.cx", clock = { now }) { _, _ ->
            if (now == 0L) """{"data":{"Media":${record(7, "A validated synopsis.")}}}"""
            else """{"data":null,"errors":[{"message":"The API has been temporarily disabled."}]}"""
        }
        assertEquals("A validated synopsis.", descriptions.resolve(7, null))
        now = 16 * 60_000L
        assertEquals("A validated synopsis.", descriptions.resolve(7, null))
        assertEquals(AniWaveResponseHint.SERVICE_DISABLED, descriptions.diagnostics().single().hint)
    }
}

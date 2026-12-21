// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class AniWaveDescriptionsTest {
    private val mapper = ObjectMapper()
    private fun record(id: Int, plot: String?, relations: String = "", format: String = "TV") =
        """{"id":$id,"format":"$format","title":{"english":"Series $id"},"description":${mapper.writeValueAsString(plot)},"relations":{"edges":[$relations]}}"""
    private fun parent(id: Int, type: String = "PREQUEL", format: String = "TV") =
        """{"relationType":"$type","node":{"id":$id,"type":"ANIME","format":"$format"}}"""
    private fun resolver(records: Map<Int, String>, requests: MutableList<Int> = mutableListOf()) =
        AniWaveDescriptions("https://aniwave.cx") { url, body ->
            assertEquals("https://aniwave.cx/api/anilist", url)
            val id = mapper.readTree(body).at("/variables/id").intValue()
            requests += id
            """{"data":{"Media":${records.getValue(id)}}}"""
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
}

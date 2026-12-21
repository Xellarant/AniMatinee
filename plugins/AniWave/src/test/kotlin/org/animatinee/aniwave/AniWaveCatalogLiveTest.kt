// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.MainPageRequest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class AniWaveCatalogLiveTest {
    @Test(timeout = 180_000)
    fun reportedTitlesHavePlotsAndRestoredShelvesReturnTheirOwnTitles() {
        assumeTrue("Explicit catalog check", System.getenv("ANIMATINEE_CATALOG_LIVE") == "1")
        runBlocking { withTimeout(150_000) {
            val provider = AniWaveProvider()
            for ((id, title) in listOf(170942 to "Blue Box", 205896 to "Full Clearing Another World",
                185756 to "As a Reincarnated Aristocrat")) {
                val detail = provider.load("https://aniwave.cx/watch/$id/ep-1")
                assertTrue("Title identity changed", detail.name.startsWith(title))
                assertTrue("Missing title synopsis", detail.plot.orEmpty().length > 100)
                assertFalse(detail.plot.orEmpty().equals("No plot found", ignoreCase = true))
            }
            val labels = mutableMapOf<String, List<String>>()
            for (label in listOf("Ecchi", "Erotica")) {
                val shelf = provider.mainPage.single { it.name == label }
                val response = provider.getMainPage(1, MainPageRequest(shelf.name, shelf.data, false))
                val titles = response.items.flatMap { it.list }.map { it.name }
                assertTrue("Restored shelf is empty", titles.isNotEmpty())
                labels[label] = titles
            }
            assertFalse("Genre filters returned the same generic list", labels["Ecchi"] == labels["Erotica"])
        } }
    }
}

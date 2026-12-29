// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.MainPageRequest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class AniWaveCatalogLiveTest {
    @Test(timeout = 180_000) fun blueBoxHasItsTitleDescription() = description(170942, "Blue Box")
    @Test(timeout = 180_000) fun fullClearingHasItsTitleDescription() = description(205896, "Full Clearing Another World")
    @Test(timeout = 180_000) fun aristocratSeasonThreeHasItsTitleDescription() = description(185756, "As a Reincarnated Aristocrat")
    @Test(timeout = 180_000) fun ecchiShelfReturnsTitles() = live { shelf("Ecchi") }
    @Test(timeout = 180_000) fun eroticaShelfReturnsTitles() = live { shelf("Erotica") }
    @Test(timeout = 180_000) fun genreFiltersReturnDifferentLists() = live {
        assertFalse("Genre filters returned the same generic list", shelf("Ecchi") == shelf("Erotica"))
    }

    @Test(timeout = 180_000) fun aniListIdSearchFindsDeathNote() = live {
        val result = AniWaveProvider().search("al 1535").single()
        assertTrue("Unexpected title for 1535", result.name.equals("Death Note", ignoreCase = true))
        assertTrue("Unexpected catalog identity", result.url == "https://aniwave.cx/watch/death-note-1535/ep-1")
    }

    @Test(timeout = 180_000) fun ghostEpisodeOneDubListingHonorsLiveAudioFlag() = live {
        val audio = AniWaveCxPlayback().audioAvailability(214703, 1)
        assertTrue("Missing explicit Ghost audio availability", audio?.sub != null && audio.dub != null)
        val url = "https://aniwave.cx/watch/ghost-meets-gal-214703/ep-1#dub"
        val provider = AniWaveProvider()
        val detail = provider.load(url) as com.lagradost.cloudstream3.AnimeLoadResponse
        val offered = detail.episodes.values.flatten().any { it.episode == 1 }
        org.junit.Assert.assertEquals("Dub listing disagrees with explicit episode availability", audio?.dub, offered)
        if (audio?.dub == false) {
            val error = org.junit.Assert.assertThrows(com.lagradost.cloudstream3.ErrorLoadingException::class.java) {
                runBlocking { provider.loadLinks(url, false, {}, {}) }
            }
            assertTrue("Missing audio-specific error", error.message.orEmpty().contains("English dub is not listed for episode 1"))
            assertFalse("Unavailable audio must not fetch a player frame", error.message.orEmpty().contains("player frame"))
        }
    }

    @Test(timeout = 180_000) fun homeWidgetsReturnTitledItems() = live {
        val widgets = AniWaveCxShelf.entries.filter { it.tab != null }
        val required = setOf("English Dubbed", "Trending", "Recently Subbed")
        val missing = required - widgets.map { it.label }.toSet()
        assertTrue("Missing home widgets: $missing", missing.isEmpty())
        for (widget in widgets) {
            assertTrue(widget.label, shelf(widget.label).all { it.isNotBlank() })
        }
    }

    private fun description(id: Int, title: String) = live {
        // A fresh provider per title prevents a cached plot from hiding an unavailable source.
        val provider = AniWaveProvider()
        val detail = provider.load("https://aniwave.cx/watch/$id/ep-1")
        assertTrue("Title identity changed for $id", detail.name.startsWith(title))
        val diagnostic = provider.descriptionDiagnostics().joinToString(" ") { it.message }
        if (id == 170942) {
            assertTrue("Missing Blue Box classification", !detail.contentRating.isNullOrBlank())
            assertTrue("Missing Blue Box score", detail.score != null)
            assertTrue("Missing main voice credits. $diagnostic", detail.actors.orEmpty().any {
                it.actor.name.isNotBlank() && !it.voiceActor?.name.isNullOrBlank()
            })
        }
        assertTrue("Missing title synopsis for $id. $diagnostic", detail.plot.orEmpty().length > 100)
        assertFalse(detail.plot.orEmpty().equals("No plot found", ignoreCase = true))
    }

    private fun live(block: suspend () -> Unit) {
        assumeTrue("Explicit catalog check", System.getenv("ANIMATINEE_CATALOG_LIVE") == "1")
        runBlocking { withTimeout(150_000) { block() } }
    }

    private suspend fun shelf(label: String): List<String> = shelfLock.withLock {
        // All shelf assertions inspect the same live response; no repeated archive requests.
        val titles = shelfResults[label] ?: run {
            val provider = AniWaveProvider()
            val definition = provider.mainPage.single { it.name == label }
            val response = provider.getMainPage(1, MainPageRequest(definition.name, definition.data, false))
            response.items.flatMap { it.list }.map { it.name }.also { shelfResults[label] = it }
        }
        assertTrue("$label shelf is empty", titles.isNotEmpty())
        titles
    }

    private companion object {
        val shelfLock = Mutex()
        val shelfResults = mutableMapOf<String, List<String>>()
    }
}

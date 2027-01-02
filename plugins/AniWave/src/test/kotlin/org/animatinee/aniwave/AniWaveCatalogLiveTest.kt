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

    @Test(timeout = 180_000) fun dubShelfExcludesExplicitZeroDubCounts() = live {
        val url = "https://aniwave.cx/api/home-widget?tab=updated-dub&page=1"
        val snapshot = aniWaveGuestPage(url)
        val root = com.fasterxml.jackson.databind.ObjectMapper().readTree(snapshot)
        assertTrue("Unreadable dub widget", root.path("status").asText() == "success" && root.path("items").isArray)
        val absent = root.path("items").filter { row -> row.path("dubCount").let {
            it.isIntegralNumber && it.canConvertToInt() && it.intValue() == 0
        } }.map { it.path("id").asInt() }.toSet()
        // Compare one snapshot, so a rotating widget cannot cause a false disagreement.
        val provider = AniWaveProvider({ requested -> if (requested == url) snapshot else aniWaveGuestPage(requested) },
            { _, _ -> error("Dub shelf filtering must not make additional POST requests") })
        val result = provider.getMainPage(1, com.lagradost.cloudstream3.MainPageRequest("English Dubbed", "DUBBED", false))
        val offered = result.items.flatMap { it.list }.map { it.url }
        assertFalse("Zero-count titles advertised as dubbed", offered.any { link -> absent.any { id ->
            Regex("/watch/(?:[a-z0-9-]+-)?$id/ep-1#dub$").containsMatchIn(link)
        } })
        assertTrue("Dub shelf lost every title", offered.isNotEmpty())
        println("Dub shelf: ${absent.size} explicit zero-count titles excluded; ${offered.size} titles retained")
    }

    @Test(timeout = 180_000) fun unknownDubCountNeedsBackgroundConfirmationBeforeAppearing() = live {
        val url = "https://aniwave.cx/api/home-widget?tab=updated-dub&page=1"
        val root = com.fasterxml.jackson.databind.ObjectMapper().readTree(aniWaveGuestPage(url))
        val candidate = root.path("items").firstOrNull {
            it.path("dubCount").canConvertToInt() && it.path("dubCount").asInt() > 0 &&
                it.path("status").asText() != "NOT_YET_RELEASED" && it.path("nextAiringEpisode").path("episode").asInt() != 1
        } ?: throw AssertionError("No positive-count title available for the live unknown-count control")
        val id = candidate.path("id").asInt()
        (candidate as com.fasterxml.jackson.databind.node.ObjectNode).remove("dubCount")
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val provider = AniWaveProvider(get = { requested ->
            if (requested == url) root.toString() else { release.await(); aniWaveGuestPage(requested) }
        }, verificationScope = scope)
        val request = com.lagradost.cloudstream3.MainPageRequest("English Dubbed", "DUBBED", false)
        fun contains(response: com.lagradost.cloudstream3.HomePageResponse) = response.items.flatMap { it.list }.any {
            Regex("/watch/(?:[a-z0-9-]+-)?$id/ep-1#dub$").containsMatchIn(it.url)
        }
        try {
            val first = withTimeout(2_000) { provider.getMainPage(1, request) }
            assertFalse("Unknown-count title was advertised before verification", contains(first))
            assertFalse("Home waited for the verification gate", release.isCompleted)
            release.complete(Unit)
            withTimeout(12_000) {
                while (!contains(provider.getMainPage(1, request))) kotlinx.coroutines.delay(50)
            }
        } finally { provider.close(); scope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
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

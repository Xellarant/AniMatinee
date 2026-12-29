// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.ErrorLoadingException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AniWaveAudioAvailabilityTest {
    private val watch = "https://aniwave.cx/watch/fixture-77/ep-1"
    private val metadata = """{"status":"success","data":{"id":77,"title":{"english":"Fixture"},
        "format":"TV","startDate":{"year":2026},"synopsis":"Publisher synopsis.","episodes":[
        {"episodeNumber":1},{"episodeNumber":2},{"episodeNumber":3}]}}"""
    private fun provider(audio: suspend (Int, Int) -> AniWaveCxAudio?) = AniWaveProvider(
        { metadata }, { _, _ -> "{}" }, audioCx = audio)
    private fun AnimeLoadResponse.numbers() = episodes.values.flatten().map { it.episode }

    @Test fun knownMissingDubNeverCreatesDubBookmarksButSubbedEditionKeepsEveryEpisode() = runBlocking {
        val provider = provider { _, _ -> AniWaveCxAudio(true, true, false) }
        val dub = provider.load("$watch#dub") as AnimeLoadResponse
        assertTrue(dub.numbers().isEmpty())
        assertTrue(dub.plot.orEmpty().contains("English dub is not listed for episode 1"))
        assertFalse(dub.plot.orEmpty().contains("checked when you play"))
        val sub = provider.load("$watch#sub") as AnimeLoadResponse
        assertEquals(listOf(1, 2, 3), sub.numbers())
        assertTrue(sub.episodes.values.flatten().all { it.data.contains("#sub|") })
    }

    @Test fun availabilityIsPerEpisodeAndDoesNotTurnUnknownIntoAbsentOrChangeAudio() = runBlocking {
        val provider = provider { _, number -> when(number) {
            1 -> AniWaveCxAudio(true, true, false)
            2 -> AniWaveCxAudio(false, false, true)
            else -> null
        } }
        val dub = provider.load("$watch#dub") as AnimeLoadResponse
        assertEquals(listOf(2, 3), dub.numbers())
        assertTrue(dub.episodes.values.flatten().all { it.data.contains("#dub|") })
        assertTrue(dub.plot.orEmpty().contains("checked when you play"))
        assertEquals(listOf(1, 3), (provider.load("$watch#sub") as AnimeLoadResponse).numbers())
    }

    @Test fun unfilteredTitleRetainsGenericEpisodesWithoutAdvertisingCheckedAudioOrProbingWholeCatalog() = runBlocking {
        val detail = provider { _, _ -> error("Unfiltered catalog must not probe audio") }.load(watch) as AnimeLoadResponse
        assertEquals(listOf(1, 2, 3), detail.numbers())
        assertTrue(detail.episodes.values.flatten().all { it.data.contains("#all|") })
    }

    @Test fun unavailableDubBookmarkReportsAudioAbsenceWithoutTryingOtherCatalogs() {
        val provider = AniWaveProvider({ error("No extra catalog requests") }, { _, _ -> error("No search") },
            resolveCx = { _, _, _, _, _ -> AniWaveCxOptions(failures = listOf(AniWaveFailure.at(
                AniWaveStage.PLAYER, "https://aniwave.cx/api/p", AniWaveProblem.NO_DUB))) })
        val error = assertThrows(ErrorLoadingException::class.java) {
            runBlocking { provider.loadLinks("$watch#dub", false, {}, {}) }
        }
        assertTrue(error.message.orEmpty().startsWith("English dub is not listed for episode 1."))
        assertFalse(error.message.orEmpty().contains("player frame"))
    }

    @Test fun recoveredCatalogAlsoFiltersExplicitlyMissingAudio() = runBlocking {
        val recovered = """{"data":{"Media":{"id":77,"title":{"english":"Fixture"},"format":"TV",
            "status":"FINISHED","airingSchedule":{"pageInfo":{"hasNextPage":false},
            "nodes":[{"episode":1,"airingAt":1000}]}}}}"""
        val provider = AniWaveProvider({ throw AniWaveRequestException(AniWaveFailure.at(
            AniWaveStage.CATALOG, "https://aniwave.bz", AniWaveProblem.HTTP, 404)) }, { _, _ -> recovered },
            audioCx = { _, _ -> AniWaveCxAudio(true, true, false) })
        val detail = provider.load("$watch#dub") as AnimeLoadResponse
        assertTrue(detail.numbers().isEmpty())
        assertTrue(detail.plot.orEmpty().contains("AniList"))
        assertTrue(detail.plot.orEmpty().contains("English dub is not listed"))
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AniWaveDubShelfProbeTest {
    private val card = AniWaveCxCard(77, "Fixture", "https://aniwave.cx/watch/77/ep-1", null, "TV", 2026, emptyList())
    private fun detail(numbers: List<Int>) = AniWaveCxDetail(card, null, null, 2026, emptyList(), null,
        numbers.map { AniWaveCxEpisode(it, null, null, null, null) })

    @Test fun boundedSamplesRotateAndFindDubsOutsideTheFirstSample() = runBlocking {
        val calls = mutableListOf<Int>()
        val probe = AniWaveDubShelfProbe { id, number ->
            assertEquals(77, id); calls += number; AniWaveCxAudio(true, true, number == 3)
        }
        assertFalse(probe.verify(detail((1..8).toList())))
        assertEquals(listOf(1, 8, 5), calls)
        assertTrue(probe.verify(detail((1..8).toList())))
        assertEquals(listOf(1, 8, 5, 2, 3), calls)
    }

    @Test fun absentOrUnknownFlagsCannotConfirmAndMissingEpisodesAreNotInvented() = runBlocking {
        var calls = 0
        val probe = AniWaveDubShelfProbe { _, _ -> calls++; null }
        assertFalse(probe.verify(detail(emptyList())))
        assertEquals(0, calls)
        assertFalse(probe.verify(detail(listOf(1, 1))))
        assertEquals(1, calls)
    }
}

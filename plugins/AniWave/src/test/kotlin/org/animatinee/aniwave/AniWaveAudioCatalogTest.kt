// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AniWaveAudioCatalogTest {
    private val subOnly = AniWaveCxAudio(true, true, false)

    @Test fun cachesEpisodeEvidenceCoalescesConcurrentLoadsAndExpiresAbsence() = runBlocking {
        var calls = 0
        var elapsed = 0L
        val catalog = AniWaveAudioCatalog({ _, _ -> calls++; delay(10); subOnly }, { elapsed })
        coroutineScope { listOf(async { catalog.check(77, listOf(1, 2), 1) },
            async { catalog.check(77, listOf(1, 2), 1) }).awaitAll() }
        assertEquals(2, calls)
        elapsed = 4 * 60 * 1000
        catalog.check(77, listOf(1), 1)
        assertEquals(2, calls)
        elapsed = 5 * 60 * 1000
        catalog.check(77, listOf(1), 1)
        assertEquals(3, calls)
        catalog.check(78, listOf(1), 1)
        assertEquals(4, calls)
    }

    @Test fun longSeriesChecksOnlyTheRequestedEpisodeWithoutInferringOtherEpisodes() = runBlocking {
        val calls = mutableListOf<Int>()
        val catalog = AniWaveAudioCatalog({ _, episode -> calls += episode; subOnly })
        assertEquals(setOf(700), catalog.check(21, (1..1100).toList(), 700).keys)
        assertEquals(listOf(700), calls)
        assertTrue(catalog.check(21, (1..1100).toList(), 1101).isEmpty())
    }

    @Test fun failuresRemainUnknownAreNotCachedAndDoNotEraseSiblingEvidence() = runBlocking {
        var failed = true
        val catalog = AniWaveAudioCatalog({ _, number ->
            if (number == 1 && failed) throw java.io.IOException("private")
            subOnly
        })
        assertEquals(setOf(2), catalog.check(77, listOf(1, 2), 1).keys)
        failed = false
        assertEquals(setOf(1, 2), catalog.check(77, listOf(1, 2), 1).keys)
    }

    @Test fun playbackDoesNotTrustACachedAbsenceAfterTimeoutAndPropagatesCancellation(): Unit = runBlocking {
        var calls = 0
        val catalog = AniWaveAudioCatalog({ _, _ ->
            when (++calls) {
                1 -> subOnly
                2 -> { delay(1_000); subOnly }
                else -> throw CancellationException("closed")
            }
        }, budgetMillis = 100)
        assertEquals(subOnly, catalog.check(77, listOf(1), 1)[1])
        assertFalse(catalog.confirmsMissingDub(77, 1))
        assertThrows(CancellationException::class.java) { runBlocking { catalog.confirmsMissingDub(77, 1) } }
        assertEquals(3, calls)
    }

    @Test fun optionalBudgetKeepsCompletedEvidenceAndParentCancellationPropagates(): Unit = runBlocking {
        val catalog = AniWaveAudioCatalog({ _, number -> if (number == 2) delay(1_000); subOnly }, budgetMillis = 100)
        assertEquals(setOf(1), catalog.check(77, listOf(1, 2), 1).keys)
        val cancelled = AniWaveAudioCatalog({ _, _ -> throw CancellationException("closed") })
        assertThrows(CancellationException::class.java) { runBlocking { cancelled.check(77, listOf(1), 1) } }
    }
}

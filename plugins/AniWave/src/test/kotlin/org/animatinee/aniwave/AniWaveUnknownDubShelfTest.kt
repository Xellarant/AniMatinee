// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import com.lagradost.cloudstream3.MainPageRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AniWaveUnknownDubShelfTest {
    private val base = "https://aniwave.cx"
    private val widget = """{"status":"success","items":[
        {"id":21,"title":{"english":"Known dub"},"format":"TV","dubCount":10},
        {"id":77,"title":{"english":"Unknown"},"format":"TV"},
        {"id":78,"title":{"english":"Zero"},"format":"TV","dubCount":0}]}
    """

    @Test fun homeReturnsBeforeVerificationAndRefreshUsesCachedCandidatesWithoutRefetching() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val ready = CompletableDeferred<Unit>()
        var reads = 0
        val verifier = AniWaveDubShelfVerifier(scope, { ready.await(); true })
        val catalog = AniWaveCxCatalog(base, { reads++; widget }, { _, _ -> error("No POSTs") }, verifier)
        try {
            val first = catalog.home(1, AniWaveCxShelf.DUBBED)
            assertEquals(listOf(21), first.cards.map { it.id })
            assertFalse(ready.isCompleted)
            assertTrue(first.hasNext)
            ready.complete(Unit)
            assertEquals(listOf(21, 77), catalog.home(1, AniWaveCxShelf.DUBBED).cards.map { it.id })
            assertEquals(1, reads)
            assertEquals(listOf(21, 77, 78), catalog.home(1, AniWaveCxShelf.TRENDING).cards.map { it.id })
        } finally { verifier.close(); scope.cancel() }
    }

    @Test fun unknownOnlyPageReturnsImmediatelyAndKeepsPaginationAvailable() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val ready = CompletableDeferred<Unit>()
        val raw = """{"status":"success","items":[{"id":77,"title":{"english":"Unknown"},"format":"TV"}]}"""
        val provider = AniWaveProvider({ url ->
            if ("home-widget" in url) raw else {
                ready.await()
                """{"status":"success","data":{"id":77,"title":{"english":"Unknown"},"format":"TV","episodes":[{"episodeNumber":1}]}}"""
            }
        }, { _, _ -> error("No metadata enrichment") }, audioCx = { _, _ -> AniWaveCxAudio(true, true, true) }, verificationScope = scope)
        try {
            val first = provider.getMainPage(1, MainPageRequest("English Dubbed", "DUBBED", false))
            assertTrue(first.items.isEmpty())
            assertTrue(first.hasNext)
            assertFalse(ready.isCompleted)
            ready.complete(Unit)
            val second = provider.getMainPage(1, MainPageRequest("English Dubbed", "DUBBED", false))
            assertEquals(listOf("$base/watch/unknown-77/ep-1#dub"), second.items.flatMap { it.list }.map { it.url })
        } finally { provider.close(); scope.cancel() }
    }

    @Test fun unconfirmedPageDoesNotStrandKnownDubsOnLaterPages() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val ready = CompletableDeferred<Unit>()
        val reads = mutableListOf<Int>()
        val verifier = AniWaveDubShelfVerifier(scope, { ready.await(); false })
        val catalog = AniWaveCxCatalog(base, { url ->
            val page = url.substringAfterLast('=').toInt()
            reads += page
            when (page) {
                1 -> """{"status":"success","items":[{"id":77,"title":{"english":"Unknown"},"format":"TV"}]}"""
                2 -> """{"status":"success","items":[{"id":21,"title":{"english":"Known"},"format":"TV","dubCount":3}]}"""
                else -> error("Unnecessary page fetch")
            }
        }, { _, _ -> error("No POSTs") }, verifier)
        try {
            assertTrue(catalog.home(1, AniWaveCxShelf.DUBBED).cards.isEmpty())
            assertEquals(listOf(1), reads)
            assertEquals(listOf(21), catalog.home(1, AniWaveCxShelf.DUBBED).cards.map { it.id })
            assertEquals(listOf(1, 2), reads)
            assertFalse(ready.isCompleted)
        } finally { verifier.close(); scope.cancel() }
    }

    @Test fun laterDubCanConfirmTitleWhileAnUnavailableFirstEpisodeDoesNotRejectTheSeason() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val calls = mutableListOf<Int>()
        val provider = AniWaveProvider({ url ->
            if ("home-widget" in url) widget else
                """{"status":"success","data":{"id":77,"title":{"english":"Unknown"},"format":"TV","episodes":[
                    {"episodeNumber":1},{"episodeNumber":2},{"episodeNumber":3},{"episodeNumber":4}]}}"""
        }, { _, _ -> error("No extra metadata") }, audioCx = { id, number ->
            assertEquals(77, id); calls += number
            AniWaveCxAudio(true, true, number == 4)
        }, verificationScope = scope)
        try {
            provider.getMainPage(1, MainPageRequest("English Dubbed", "DUBBED", false))
            val refreshed = provider.getMainPage(1, MainPageRequest("English Dubbed", "DUBBED", false))
            assertEquals(2, refreshed.items.flatMap { it.list }.size)
            assertEquals(listOf(1, 4), calls)
        } finally { provider.close(); scope.cancel() }
    }
}

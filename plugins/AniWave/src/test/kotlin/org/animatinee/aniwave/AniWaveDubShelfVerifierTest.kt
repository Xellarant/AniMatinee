// SPDX-License-Identifier: GPL-3.0-or-later
package org.animatinee.aniwave

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class AniWaveDubShelfVerifierTest {
    private fun card(id: Int) = AniWaveCxCard(id, "Title $id", "https://aniwave.cx/watch/$id/ep-1", null, "TV", 2026, emptyList())

    @Test fun pendingDoesNotBlockOrAdvertiseAndPositiveEvidenceExpiresWithoutSliding() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val ready = CompletableDeferred<Unit>()
        var now = 0L
        var calls = 0
        val verifier = AniWaveDubShelfVerifier(scope, { calls++; ready.await(); true }, { now })
        try {
            assertFalse(verifier.offer(card(77)))
            assertFalse(verifier.offer(card(77)))
            assertEquals(1, calls)
            ready.complete(Unit)
            assertTrue(verifier.offer(card(77)))
            now = 240_000
            assertTrue(verifier.offer(card(77)))
            assertEquals(1, calls)
            now = 300_000
            assertFalse(verifier.offer(card(77)))
            assertTrue(verifier.offer(card(77)))
            assertEquals(2, calls)
        } finally { verifier.close(); scope.cancel() }
    }

    @Test fun oneWorkerAndBoundedQueueCoalesceRepeatedRequests() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val ready = CompletableDeferred<Unit>()
        val calls = mutableListOf<Int>()
        val verifier = AniWaveDubShelfVerifier(scope, { calls += it.id; ready.await(); true })
        try {
            repeat(10) { assertFalse(verifier.offer(card(1))) }
            (2..1000).forEach { verifier.offer(card(it)) }
            assertEquals(listOf(1), calls)
            ready.complete(Unit)
            assertEquals((1..12).toList(), calls)
            (1..12).forEach { assertTrue(verifier.offer(card(it))) }
        } finally { verifier.close(); scope.cancel() }
    }

    @Test fun failedVerificationStaysHiddenAndRetriesAfterCooldown() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var now = 0L
        var calls = 0
        val verifier = AniWaveDubShelfVerifier(scope, { if (++calls == 1) throw java.io.IOException("private"); true }, { now })
        try {
            assertFalse(verifier.offer(card(1)))
            assertFalse(verifier.offer(card(1)))
            assertEquals(1, calls)
            now = 60_000
            assertFalse(verifier.offer(card(1)))
            assertTrue(verifier.offer(card(1)))
            assertEquals(2, calls)
        } finally { verifier.close(); scope.cancel() }
    }

    @Test fun explicitZeroInvalidatesEvenAnInFlightPositiveAndCanLaterExpire() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val ready = CompletableDeferred<Unit>()
        var now = 0L
        var calls = 0
        val verifier = AniWaveDubShelfVerifier(scope, { calls++; ready.await(); true }, { now })
        try {
            assertFalse(verifier.offer(card(1)))
            verifier.forget(1)
            ready.complete(Unit)
            assertFalse(verifier.offer(card(1)))
            assertEquals(1, calls)
            now = 300_000
            assertFalse(verifier.offer(card(1)))
            assertTrue(verifier.offer(card(1)))
            assertEquals(2, calls)
        } finally { verifier.close(); scope.cancel() }
    }

    @Test fun verificationOrRateLimitPausesAndDropsQueuedChecks() = runBlocking {
        for (status in listOf(403, 429)) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val ready = CompletableDeferred<Unit>()
            var now = 0L
            var calls = 0
            val verifier = AniWaveDubShelfVerifier(scope, {
                calls++; ready.await()
                throw AniWaveRequestException(AniWaveFailure.at(AniWaveStage.CATALOG, "https://aniwave.bz", AniWaveProblem.HTTP, status))
            }, { now })
            try {
                verifier.offer(card(1)); verifier.offer(card(2)); verifier.offer(card(3))
                ready.complete(Unit)
                assertEquals(1, calls)
                assertFalse(verifier.offer(card(4)))
                assertEquals(1, calls)
                now = 60_000
                assertFalse(verifier.offer(card(4)))
                assertEquals(2, calls)
            } finally { verifier.close(); scope.cancel() }
        }
    }

    @Test fun freshPublisherPositiveCannotBeOverwrittenByOlderBackgroundFailure() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val ready = CompletableDeferred<Unit>()
        val verifier = AniWaveDubShelfVerifier(scope, { ready.await(); false })
        try {
            verifier.offer(card(1))
            verifier.confirm(1)
            ready.complete(Unit)
            assertTrue(verifier.offer(card(1)))
        } finally { verifier.close(); scope.cancel() }
    }

    @Test fun longestServerRetryAfterIsNotShortenedByALaterFailure() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var now = 0L
        var calls = 0
        val verifier = AniWaveDubShelfVerifier(scope, {
            calls++
            throw AniWaveRequestException(AniWaveFailure.at(AniWaveStage.METADATA, "https://graphql.anilist.co", AniWaveProblem.DNS),
                listOf(AniWaveFailure.at(AniWaveStage.METADATA, "https://aniwave.bz", AniWaveProblem.HTTP, 429, retrySeconds = 3600)))
        }, { now })
        try {
            verifier.offer(card(1))
            now = 60_000
            assertFalse(verifier.offer(card(2)))
            now = 3_599_000
            assertFalse(verifier.offer(card(2)))
            assertEquals(1, calls)
            now = 3_600_000
            assertFalse(verifier.offer(card(2)))
            assertEquals(2, calls)
        } finally { verifier.close(); scope.cancel() }
    }

    @Test fun timedOutWorkIsCancelledAndNeverAdvertised(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val cancelled = CompletableDeferred<Unit>()
        val verifier = AniWaveDubShelfVerifier(scope, {
            try { CompletableDeferred<Unit>().await(); true } finally { cancelled.complete(Unit) }
        }, budgetMillis = 50)
        try {
            assertFalse(verifier.offer(card(1)))
            withTimeout(2_000) { cancelled.await() }
            assertFalse(verifier.offer(card(1)))
        } finally { verifier.close(); scope.cancel() }
    }

    @Test fun closingCancelsActiveWorkAndQueuedWork(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val cancelled = CompletableDeferred<Unit>()
        var calls = 0
        val verifier = AniWaveDubShelfVerifier(scope, {
            calls++
            try { CompletableDeferred<Unit>().await(); true } finally { cancelled.complete(Unit) }
        })
        try {
            verifier.offer(card(1)); verifier.offer(card(2))
            verifier.close()
            withTimeout(2_000) { cancelled.await() }
            assertFalse(verifier.offer(card(1)))
            assertFalse(verifier.offer(card(3)))
            assertEquals(1, calls)
        } finally { verifier.close(); scope.cancel() }
    }

    @Test fun cacheHasBoundedMemory() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var calls = 0
        val verifier = AniWaveDubShelfVerifier(scope, { calls++; true })
        try {
            (1..257).forEach { verifier.offer(card(it)) }
            assertEquals(257, calls)
            assertFalse(verifier.offer(card(1)))
            assertEquals(258, calls)
        } finally { verifier.close(); scope.cancel() }
    }

    @Test fun independentCancellationDoesNotLeaveAnEntryPermanentlyPending() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var calls = 0
        val verifier = AniWaveDubShelfVerifier(scope, {
            if (++calls == 1) throw kotlinx.coroutines.CancellationException("cancelled")
            true
        })
        try {
            assertFalse(verifier.offer(card(1)))
            assertFalse(verifier.offer(card(1)))
            assertTrue(verifier.offer(card(1)))
            assertEquals(2, calls)
        } finally { verifier.close(); scope.cancel() }
    }
}

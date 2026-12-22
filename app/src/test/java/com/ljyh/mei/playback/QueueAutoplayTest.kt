package com.ljyh.mei.playback

import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.QueueAutoplayCapability
import com.ljyh.mei.source.api.QueueAutoplayResult
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRef
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueAutoplayTest {
    private val first = Track(TrackRef(ProviderIds.APPLE_MUSIC, "1"), "First", emptyList())
    private val second = Track(TrackRef(ProviderIds.APPLE_MUSIC, "2"), "Second", emptyList())
    private val seed = listOf(first.ref)

    private inner class Provider : QueueAutoplayCapability {
        var starts = 0
        var continuations = 0
        var next: suspend () -> List<Track> = { listOf(second) }

        override suspend fun startQueueAutoplay(seed: List<TrackRef>): QueueAutoplayResult {
            starts++
            return QueueAutoplayResult("ra.station", listOf(first))
        }

        override suspend fun nextQueueAutoplayTracks(stationId: String): List<Track> {
            assertEquals("ra.station", stationId)
            continuations++
            return next()
        }
    }

    @Test fun shuffledPlaylistKeepsItsEntireOrderAcrossTwoBatches() {
        val order = listOf(4, 3, 5, 1, 2, 0)
        assertFalse(needsAutoplayRefill(order, 5))
        assertTrue(needsAutoplayRefill(order, 0))
        val extended = appendAutoplayOrder(order, 3)
        assertEquals(order + listOf(6, 7, 8), extended)
        assertFalse(needsAutoplayRefill(extended, 0))
        assertTrue(needsAutoplayRefill(extended, 8))
        assertEquals(extended + listOf(9, 10), appendAutoplayOrder(extended, 2))
    }

    @Test fun shuffleKeepsRecommendationsAfterRemainingPlaylistEntries() {
        val mixed = listOf(5, 2, 4, 0, 3, 1)
        assertEquals(listOf(2, 0, 3, 1, 5, 4), autoplayLast(mixed) { it >= 4 })
    }

    @Test fun duplicateFirstBatchRequestsContinuation() = runTest {
        val provider = Provider()
        val accepted = mutableListOf<Track>()
        assertTrue(QueueAutoplay(provider).load({ seed }) { accepted.addAll(freshStationTracks(it, seed.toSet())) })
        assertEquals(listOf(second), accepted)
        assertEquals(1, provider.starts)
        assertEquals(1, provider.continuations)
    }

    @Test fun emptyBatchesHaveABoundedRetryBudget() = runTest {
        val provider = Provider().apply { next = { emptyList() } }
        assertFalse(QueueAutoplay(provider).load({ seed }) { false })
        assertEquals(3, provider.starts + provider.continuations)
    }

    @Test fun expiredContinuationStartsFromTheNewTail() = runTest {
        val provider = Provider()
        val session = QueueAutoplay(provider)
        assertTrue(session.load({ seed }) { true })
        provider.next = { throw SourceException(SourceErrorCode.NOT_FOUND) }
        assertTrue(session.load({ listOf(second.ref) }) { it == listOf(first) })
        assertEquals(2, provider.starts)
        assertEquals(1, provider.continuations)
    }

    @Test fun cancelledSessionCannotAppendLateResults() = runTest {
        val provider = Provider()
        val session = QueueAutoplay(provider)
        assertTrue(session.load({ seed }) { true })
        val response = CompletableDeferred<List<Track>>()
        provider.next = { withContext(NonCancellable) { response.await() } }
        var appended = false
        val request = launch(start = CoroutineStart.UNDISPATCHED) {
            session.load({ seed }) { appended = true; true }
        }
        request.cancel()
        response.complete(listOf(second))
        request.join()
        assertFalse(appended)
    }
}

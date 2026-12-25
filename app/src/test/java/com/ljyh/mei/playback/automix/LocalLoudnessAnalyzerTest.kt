package com.ljyh.mei.playback.automix

import kotlin.math.log10
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Local loudness analysis with a fake decoder:
 *
 *  - the chunked decode loop of [LocalLoudnessAnalyzer] (windowing, duration caps, EOF handling,
 *    concatenation and the resulting 50 fps curve), and
 *  - the [LocalLoudnessEngine] cache/single-flight shell (LRU, prefetch+plan sharing one decode,
 *    serialized decodes, clear/close cancellation and retry after failure).
 *
 * The engine is parameterised by the source handle, so the whole test stays pure JVM; only the
 * thin [LocalLoudnessAnalyzer] adapter (Android Uri/MediaExtractor/MediaCodec) is not covered.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LocalLoudnessAnalyzerTest {
    private val rate = AnalysisPcmBuffer.SAMPLE_RATE

    private fun samplesFor(ms: Long, value: Float = 0.25f): FloatArray =
        FloatArray((ms * rate / 1_000L).toInt()) { value }

    @Test
    fun decodesWholeFileInThirtySecondWindows() = runTest {
        val totalMs = 45_000L
        val calls = ArrayList<Pair<Long, Long>>()
        val result = analyzeLocalLoudness(0L) { startMs, durationMs ->
            calls += startMs to durationMs
            val remaining = (totalMs - startMs).coerceAtLeast(0L)
            if (remaining <= 0L) {
                FloatArray(0)
            } else {
                // First 30 s loud, the rest quiet: the curve times must survive concatenation.
                samplesFor(minOf(durationMs, remaining), if (startMs < 30_000L) 0.1f else 0.001f)
            }
        }
        val loudness = checkNotNull(result)

        assertEquals(listOf(0L to 30_000L, 30_000L to 30_000L), calls)
        assertEquals(45_000L, loudness.durationMs)
        assertEquals(2_250, loudness.samples.size)
        assertEquals(20.0 * log10(0.1), loudness.samples[50].value, 0.05)
        assertEquals(20.0 * log10(0.001), loudness.samples[1_600].value, 0.1)
        assertEquals(44.98, loudness.samples.last().songTime, 1e-12)
    }

    @Test
    fun positiveHintCapsTheDecodeBeforeTheEnd() = runTest {
        val calls = ArrayList<Pair<Long, Long>>()
        val result = analyzeLocalLoudness(60_000L) { startMs, durationMs ->
            calls += startMs to durationMs
            samplesFor(durationMs)
        }
        val loudness = checkNotNull(result)

        assertEquals(listOf(0L to 30_000L, 30_000L to 30_000L), calls)
        assertEquals(60_000L, loudness.durationMs)
        assertEquals(3_000, loudness.samples.size)
    }

    @Test
    fun hintlessDecodeIsCappedAt299Seconds() = runTest {
        val calls = ArrayList<Pair<Long, Long>>()
        val result = analyzeLocalLoudness(0L) { startMs, durationMs ->
            calls += startMs to durationMs
            samplesFor(durationMs)
        }
        val loudness = checkNotNull(result)

        assertEquals(10, calls.size)
        assertEquals(0L to 30_000L, calls.first())
        assertEquals(270_000L to 29_000L, calls.last())
        assertEquals(299_000L, loudness.durationMs)
        assertEquals(14_950, loudness.samples.size)
    }

    @Test
    fun aHintAboveTheCapIsClamped() = runTest {
        val calls = ArrayList<Pair<Long, Long>>()
        val result = analyzeLocalLoudness(600_000L) { startMs, durationMs ->
            calls += startMs to durationMs
            samplesFor(durationMs)
        }
        val loudness = checkNotNull(result)

        assertEquals(299_000L, loudness.durationMs)
        assertEquals(270_000L to 29_000L, calls.last())
    }

    @Test
    fun eofAtAWindowBoundaryStopsOnTheEmptyWindow() = runTest {
        val calls = ArrayList<Pair<Long, Long>>()
        val result = analyzeLocalLoudness(0L) { startMs, durationMs ->
            calls += startMs to durationMs
            if (startMs == 0L) samplesFor(durationMs) else FloatArray(0)
        }
        val loudness = checkNotNull(result)

        assertEquals(listOf(0L to 30_000L, 30_000L to 30_000L), calls)
        assertEquals(30_000L, loudness.durationMs)
        assertEquals(1_500, loudness.samples.size)
    }

    @Test
    fun aFailureAfterTheFirstWindowKeepsTheDecodedPrefix() = runTest {
        val result = analyzeLocalLoudness(0L) { startMs, durationMs ->
            if (startMs == 0L) samplesFor(durationMs) else throw IllegalStateException("past EOF")
        }
        val loudness = checkNotNull(result)

        assertEquals(30_000L, loudness.durationMs)
        assertEquals(1_500, loudness.samples.size)
    }

    @Test
    fun aFailureInTheFirstWindowIsRethrown() = runTest {
        var thrown: Throwable? = null
        try {
            analyzeLocalLoudness(0L) { _, _ -> throw IllegalStateException("cannot decode") }
        } catch (error: IllegalStateException) {
            thrown = error
        }
        assertTrue(thrown is IllegalStateException)
    }

    @Test
    fun emptyOrSubFrameAudioYieldsNoLoudness() = runTest {
        assertNull(analyzeLocalLoudness(0L) { _, _ -> FloatArray(0) })
        assertNull(analyzeLocalLoudness(0L) { _, _ -> FloatArray(100) { 0.25f } })
    }

    @Test
    fun curveCachesByMediaId() = runTest {
        var decodeCalls = 0
        val engine = LocalLoudnessEngine<String>(
            resolve = { "uri:$it" },
            decode = { _, _, _ ->
                decodeCalls++
                samplesFor(1_000L)
            },
        )
        try {
            val first = engine.curve("track", 1_000L)
            val second = engine.curve("track", 1_000L)
            assertNotNull(first)
            assertSame(first, second)
            assertEquals(1, decodeCalls)
            assertSame(first, engine.cached("track"))
        } finally {
            engine.close()
        }
    }

    @Test
    fun cacheEvictsLeastRecentlyUsedBeyondEight() = runTest {
        var decodeCalls = 0
        val engine = LocalLoudnessEngine<String>(
            resolve = { "uri:$it" },
            decode = { _, _, _ ->
                decodeCalls++
                samplesFor(1_000L)
            },
        )
        try {
            for (index in 0 until 8) {
                assertNotNull(engine.curve("track-$index", 1_000L))
            }
            // Reading an entry refreshes it; inserting a ninth must evict the least recently used.
            assertNotNull(engine.cached("track-0"))
            assertNotNull(engine.curve("track-8", 1_000L))
            assertNotNull(engine.cached("track-0"))
            assertNull(engine.cached("track-1"))
            assertEquals(9, decodeCalls)
        } finally {
            engine.close()
        }
    }

    @Test
    fun prefetchAndCurveDecodeOnce() = runTest {
        var decodeCalls = 0
        val engine = LocalLoudnessEngine<String>(
            resolve = { "uri:$it" },
            decode = { _, _, _ ->
                decodeCalls++
                samplesFor(1_000L)
            },
        )
        try {
            engine.prefetch("track", 1_000L)
            assertNotNull(engine.curve("track", 1_000L))
            assertEquals(1, decodeCalls)
            assertNotNull(engine.cached("track"))
        } finally {
            engine.close()
        }
    }

    @Test
    fun concurrentCurvesShareOneDecode() = runTest {
        var decodeCalls = 0
        val engine = LocalLoudnessEngine<String>(
            resolve = { "uri:$it" },
            decode = { _, _, _ ->
                decodeCalls++
                samplesFor(1_000L)
            },
        )
        try {
            val first = async { engine.curve("track", 1_000L) }
            val second = async { engine.curve("track", 1_000L) }
            assertNotNull(first.await())
            assertNotNull(second.await())
            assertEquals(1, decodeCalls)
        } finally {
            engine.close()
        }
    }

    @Test
    fun prefetchIsNonBlockingAndJoinsThePlan() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var decodeCalls = 0
        val engine = LocalLoudnessEngine<String>(
            resolve = { "uri:$it" },
            decode = { _, _, _ ->
                decodeCalls++
                started.complete(Unit)
                release.await()
                samplesFor(1_000L)
            },
        )
        try {
            engine.prefetch("track", 1_000L)
            started.await()
            // prefetch returned before the decode finished; the planning call joins the same job.
            assertEquals(1, decodeCalls)
            val plan = async { engine.curve("track", 1_000L) }
            release.complete(Unit)
            assertNotNull(plan.await())
            assertEquals(1, decodeCalls)
        } finally {
            engine.close()
        }
    }

    @Test
    fun differentTracksAreDecodedSerially() = runTest {
        val firstStarted = CompletableDeferred<Unit>()
        val firstRelease = CompletableDeferred<Unit>()
        val secondResolved = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val active = ArrayList<String>()
        var maxActive = 0
        val engine = LocalLoudnessEngine<String>(
            resolve = { mediaId ->
                if (mediaId == "second") secondResolved.complete(Unit)
                "uri:$mediaId"
            },
            decode = { uri, _, _ ->
                val now = active.size + 1
                if (now > maxActive) maxActive = now
                active.add(uri)
                try {
                    if (uri == "uri:first") {
                        firstStarted.complete(Unit)
                        firstRelease.await()
                    } else {
                        secondStarted.complete(Unit)
                    }
                    samplesFor(1_000L)
                } finally {
                    active.remove(uri)
                }
            },
        )
        try {
            val first = async { engine.curve("first", 1_000L) }
            firstStarted.await()
            val second = async { engine.curve("second", 1_000L) }
            secondResolved.await()
            // Give the second job time to reach the mutex; it must not enter decode while the
            // first holds it. (Without the mutex, 100 ms is ample for it to start.)
            withContext(Dispatchers.Default) { delay(100) }
            assertTrue("second decode must wait for the first", !secondStarted.isCompleted)
            firstRelease.complete(Unit)
            assertNotNull(first.await())
            assertNotNull(second.await())
            assertTrue(secondStarted.isCompleted)
            assertEquals(1, maxActive)
        } finally {
            engine.close()
        }
    }

    @Test
    fun clearCancelsInFlightAndAllowsRetry() = runTest {
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        var decodeCalls = 0
        val engine = LocalLoudnessEngine<String>(
            resolve = { "uri:$it" },
            decode = { _, _, _ ->
                decodeCalls++
                if (decodeCalls == 1) {
                    started.complete(Unit)
                    never.await()
                }
                samplesFor(1_000L)
            },
        )
        try {
            val pending = async { engine.curve("track", 1_000L) }
            started.await()
            engine.clear()
            assertNull(pending.await())
            assertNull(engine.cached("track"))
            assertNotNull(engine.curve("track", 1_000L))
            assertEquals(2, decodeCalls)
            assertNotNull(engine.cached("track"))
            engine.clear()
            assertNull(engine.cached("track"))
        } finally {
            engine.close()
        }
    }

    @Test
    fun closeCancelsInFlightAndRejectsLaterCalls() = runTest {
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val engine = LocalLoudnessEngine<String>(
            resolve = { "uri:$it" },
            decode = { _, _, _ ->
                started.complete(Unit)
                never.await()
                samplesFor(1_000L)
            },
        )
        try {
            val pending = async { engine.curve("track", 1_000L) }
            started.await()
            engine.close()
            assertNull(pending.await())
            assertNull(engine.cached("track"))
            assertNull(engine.curve("track", 1_000L))
            engine.prefetch("track", 1_000L)
        } finally {
            engine.close()
        }
    }

    @Test
    fun failuresAreNotCachedAndCanRetry() = runTest {
        var decodeCalls = 0
        val engine = LocalLoudnessEngine<String>(
            resolve = { "uri:$it" },
            decode = { _, _, _ ->
                decodeCalls++
                if (decodeCalls == 1) throw IllegalStateException("decode failed")
                samplesFor(1_000L)
            },
        )
        try {
            assertNull(engine.curve("track", 1_000L))
            assertNull(engine.cached("track"))
            assertNotNull(engine.curve("track", 1_000L))
            assertEquals(2, decodeCalls)
            assertNotNull(engine.cached("track"))
        } finally {
            engine.close()
        }
    }

    @Test
    fun missingLocalSourceIsAMissAndRetryable() = runTest {
        var resolveCalls = 0
        var available = false
        val engine = LocalLoudnessEngine<String>(
            resolve = {
                resolveCalls++
                if (available) "uri:$it" else null
            },
            decode = { _, _, _ -> samplesFor(1_000L) },
        )
        try {
            assertNull(engine.curve("track", 1_000L))
            assertNull(engine.cached("track"))
            available = true
            assertNotNull(engine.curve("track", 1_000L))
            assertEquals(2, resolveCalls)
            assertNotNull(engine.cached("track"))
        } finally {
            engine.close()
        }
    }

    @Test
    fun durationHintIsPassedToTheDecoder() = runTest {
        val calls = ArrayList<Pair<Long, Long>>()
        val engine = LocalLoudnessEngine<String>(
            resolve = { "uri:$it" },
            decode = { _, startMs, durationMs ->
                calls += startMs to durationMs
                samplesFor(durationMs)
            },
        )
        try {
            val loudness = checkNotNull(engine.curve("track", 60_000L))
            assertEquals(listOf(0L to 30_000L, 30_000L to 30_000L), calls)
            assertEquals(60_000L, loudness.durationMs)
            assertSame(loudness, engine.cached("track"))
        } finally {
            engine.close()
        }
    }
}

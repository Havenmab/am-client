package com.ljyh.mei.playback.automix

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure post-processing of the InstrumentActivity rows: threshold + moving-average smoothing,
 * interval merging / minimum length, coverage windows and the leading-vocal helper. The ONNX
 * runtime path itself is exercised offline (model-conversion notes); AutoMixInstrumentActivity.
 * fromRows is pinned here so the row mapping is testable without ONNX Runtime.
 */
class AutoMixInstrumentActivityTest {
    private val frame = AutoMixMelFrontend.FRAME_SECONDS // 0.05 s

    @Test
    fun fromRowsTrimsEachRowToFrames() {
        val activity = AutoMixInstrumentActivity.fromRows(
            vocals = floatArrayOf(1f, 2f, 3f, 4f),
            drums = floatArrayOf(5f, 6f, 7f, 8f),
            bass = floatArrayOf(9f, 10f, 11f, 12f),
            others = floatArrayOf(13f, 14f, 15f, 16f),
            frames = 3,
        )
        assertEquals(3, activity.frameCount)
        assertArrayEquals(floatArrayOf(1f, 2f, 3f), activity.vocals, 0f)
        assertArrayEquals(floatArrayOf(5f, 6f, 7f), activity.drums, 0f)
        assertArrayEquals(floatArrayOf(9f, 10f, 11f), activity.bass, 0f)
        assertArrayEquals(floatArrayOf(13f, 14f, 15f), activity.others, 0f)
        assertEquals(3 * frame, activity.durationSeconds, 1e-12)

        // the shortest row caps the result when the rows disagree
        val short = AutoMixInstrumentActivity.fromRows(
            vocals = floatArrayOf(1f, 2f, 3f), drums = floatArrayOf(5f, 6f),
            bass = floatArrayOf(7f, 8f, 9f), others = floatArrayOf(1f, 1f, 1f), frames = 3,
        )
        assertEquals(2, short.frameCount)
    }

    @Test
    fun unsmoothedThresholdIsAnInclusiveComparison() {
        val flags = AutoMixInstrumentActivityPost.significantVocals(
            vocals = floatArrayOf(0.44f, 0.45f, 0.46f),
            frameSeconds = frame,
            threshold = 0.45f,
            smoothingSeconds = 0.0, // exactly one frame
        )
        assertArrayEquals(booleanArrayOf(false, true, true), flags)
    }

    @Test
    fun shortSpikeIsSmoothedOut() {
        val vocals = FloatArray(100) { 0.1f }
        for (index in 30..32) vocals[index] = 0.9f // 3 frames = 0.15 s
        val flags = AutoMixInstrumentActivityPost.significantVocals(vocals, frame, 0.45f, 0.5)
        // window = 10 frames: the best mean is 0.1 + 0.8 * 3/10 = 0.34 < 0.45
        assertTrue("no frame should pass: " + flags.count { it }, flags.none { it })
        val activity = AutoMixInstrumentActivity(vocals, FloatArray(100), FloatArray(100), FloatArray(100))
        assertTrue(activity.vocalIntervals().isEmpty())
        // without smoothing the spike is visible as flags, but is dropped by the 0.25 s minimum
        val raw = activity.significantVocals(smoothingSeconds = 0.0)
        assertEquals(3, raw.count { it })
        assertTrue(activity.vocalIntervals(smoothingSeconds = 0.0).isEmpty())
    }

    @Test
    fun plateauBecomesOneVocalIntervalAfterSmoothing() {
        val vocals = FloatArray(100) { 0.1f }
        for (index in 20..49) vocals[index] = 0.6f // 1.0 .. 2.5 s at 0.6
        val flags = AutoMixInstrumentActivityPost.significantVocals(vocals, frame, 0.45f, 0.5)
        // 10-frame window, half = 5: mean >= 0.45 requires >= 7 plateau frames in the window
        assertFalse(flags[21])
        assertTrue(flags[22])
        assertTrue(flags[48])
        assertFalse(flags[49])

        val intervals = AutoMixInstrumentActivityPost.vocalIntervals(flags, frame)
        assertEquals(1, intervals.size)
        assertEquals(22 * frame, intervals[0].startSeconds, 1e-9)
        assertEquals(49 * frame, intervals[0].endSeconds, 1e-9)
        assertEquals(1.35, intervals[0].durationSeconds, 1e-9)
        assertEquals((intervals[0].startSeconds + intervals[0].endSeconds) / 2.0, intervals[0].midpointSeconds, 1e-12)

        // raw thresholding keeps the plateau edges exactly
        val raw = AutoMixInstrumentActivityPost.vocalIntervals(
            AutoMixInstrumentActivityPost.significantVocals(vocals, frame, 0.45f, 0.0), frame,
        )
        assertEquals(1, raw.size)
        assertEquals(20 * frame, raw[0].startSeconds, 1e-9)
        assertEquals(50 * frame, raw[0].endSeconds, 1e-9)
    }

    @Test
    fun intervalsMergeAcrossSmallGapsAndDropShortRuns() {
        val flags = BooleanArray(96)
        for (index in 10..19) flags[index] = true // 0.50 .. 1.00 s
        for (index in 23..32) flags[index] = true // 1.15 .. 1.65 s; gap 0.15 s <= 0.30 s
        for (index in 45..48) flags[index] = true // 2.25 .. 2.45 s; 0.20 s < 0.25 s minimum
        for (index in 60..79) flags[index] = true // 3.00 .. 4.00 s

        val intervals = AutoMixInstrumentActivityPost.vocalIntervals(flags, frame)
        assertEquals(2, intervals.size)
        assertEquals(0.50, intervals[0].startSeconds, 1e-9)
        assertEquals(1.65, intervals[0].endSeconds, 1e-9)
        assertEquals(3.00, intervals[1].startSeconds, 1e-9)
        assertEquals(4.00, intervals[1].endSeconds, 1e-9)
    }

    @Test
    fun mergeGapBoundaryIsInclusive() {
        // gap of exactly 6 frames = 0.30 s merges
        val boundary = BooleanArray(31)
        for (index in 0..9) boundary[index] = true
        for (index in 16..25) boundary[index] = true
        val merged = AutoMixInstrumentActivityPost.vocalIntervals(boundary, frame)
        assertEquals(1, merged.size)
        assertEquals(0.0, merged[0].startSeconds, 1e-12)
        assertEquals(26 * frame, merged[0].endSeconds, 1e-9)

        // gap of 7 frames = 0.35 s stays separate
        val separate = BooleanArray(32)
        for (index in 0..9) separate[index] = true
        for (index in 17..26) separate[index] = true
        val two = AutoMixInstrumentActivityPost.vocalIntervals(separate, frame)
        assertEquals(2, two.size)
        assertEquals(10 * frame, two[0].endSeconds, 1e-9)
        assertEquals(17 * frame, two[1].startSeconds, 1e-9)
    }

    @Test
    fun coverageAndLeadingVocalsMeasureTheWindow() {
        val flags = BooleanArray(120) // 6 s
        for (index in 20..29) flags[index] = true // 1.0 .. 1.5 s
        for (index in 80..99) flags[index] = true // 4.0 .. 5.0 s
        assertEquals(1.0, AutoMixInstrumentActivityPost.vocalCoverage(flags, frame, 1.0, 1.5), 1e-12)
        assertEquals(0.0, AutoMixInstrumentActivityPost.vocalCoverage(flags, frame, 0.5, 1.0), 1e-12)
        assertEquals(0.5, AutoMixInstrumentActivityPost.vocalCoverage(flags, frame, 0.5, 1.5), 1e-12)
        assertEquals(0.5, AutoMixInstrumentActivityPost.vocalCoverage(flags, frame, 4.5, 5.5), 1e-12)
        assertEquals(0.0, AutoMixInstrumentActivityPost.vocalCoverage(flags, frame, 2.0, 2.0), 0.0)
        assertTrue(AutoMixInstrumentActivityPost.hasSignificantVocals(flags, frame, 1.0, 1.5))
        assertTrue(AutoMixInstrumentActivityPost.hasSignificantVocals(flags, frame, 0.5, 1.5, 0.5))
        assertFalse(AutoMixInstrumentActivityPost.hasSignificantVocals(flags, frame, 0.5, 1.5, 0.75))
        assertFalse(AutoMixInstrumentActivityPost.hasSignificantVocals(flags, frame, 0.0, 6.0))

        // leading-vocal window over a smoothed activity: plateau 7.5 .. 9.5 s in a 10 s song
        val vocals = FloatArray(200) { 0.1f }
        for (index in 150..189) vocals[index] = 0.6f
        val activity = AutoMixInstrumentActivity(vocals, FloatArray(200), FloatArray(200), FloatArray(200))
        assertFalse("5 s window is only ~37% vocal", activity.hasLeadingVocals(10.0, windowSeconds = 5.0))
        assertTrue("2.5 s window is mostly vocal", activity.hasLeadingVocals(10.0, windowSeconds = 2.5))
    }

    @Test
    fun emptyAndQuietActivitiesProduceNothing() {
        val empty = AutoMixInstrumentActivity(FloatArray(0), FloatArray(0), FloatArray(0), FloatArray(0))
        assertTrue(empty.significantVocals().isEmpty())
        assertTrue(empty.vocalIntervals().isEmpty())
        assertEquals(0.0, empty.vocalCoverage(0.0, 1.0), 0.0)
        assertFalse(empty.hasLeadingVocals(1.0))
        assertEquals(0f, empty.vocalAt(0.0), 0f)
        assertEquals(0.0, empty.durationSeconds, 0.0)

        val quiet = AutoMixInstrumentActivity(
            vocals = FloatArray(50) { 0.1f },
            drums = FloatArray(50) { 0.2f },
            bass = FloatArray(50) { 0.1f },
            others = FloatArray(50) { 0.05f },
        )
        assertTrue(quiet.significantVocals().none { it })
        assertTrue(quiet.vocalIntervals().isEmpty())
        assertEquals(AutoMixInstrument.DRUMS, quiet.dominantAt(1.0))
    }

    @Test
    fun frameLookupsClampAndDominantPicksTheLargestRow() {
        val activity = AutoMixInstrumentActivity(
            vocals = floatArrayOf(0.2f, 0.6f, 0.1f),
            drums = floatArrayOf(0.8f, 0.3f, 0.2f),
            bass = floatArrayOf(0.1f, 0.2f, 0.9f),
            others = floatArrayOf(0.05f, 0.1f, 0.05f),
        )
        assertEquals(0.2f, activity.vocalAt(0.0), 1e-6f)
        assertEquals(0.6f, activity.vocalAt(0.06), 1e-6f) // frame 1
        assertEquals(0.1f, activity.vocalAt(10.0), 1e-6f) // clamped to the last frame
        assertEquals(0.2f, activity.vocalAt(-1.0), 1e-6f) // clamped to the first frame
        assertEquals(AutoMixInstrument.DRUMS, activity.dominantAt(0.0))
        assertEquals(AutoMixInstrument.VOCALS, activity.dominantAt(0.05))
        assertEquals(AutoMixInstrument.BASS, activity.dominantAt(0.1))
        assertEquals(0.8f, activity.drumAt(0.0), 1e-6f)
        assertEquals(0.9f, activity.bassAt(0.11), 1e-6f)
        assertEquals(0.15, activity.durationSeconds, 1e-9)
    }
}

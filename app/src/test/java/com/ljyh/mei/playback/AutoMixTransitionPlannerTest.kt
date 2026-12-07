package com.ljyh.mei.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The planner is MeloX's: the duration comes from the bar counts, then every pair of beat-aligned start
 * points is scored. These cases pin the parts a port gets wrong most easily: which pair wins when the
 * signals are flat, the confidence gate, the octave alignment of the incoming tempo, and the candidate
 * list that merges beats with downbeats.
 */
class AutoMixTransitionPlannerTest {
    private val options = AutoMixTransitionOptions(
        transitionBars = 8,
        tailCutBars = 0,
        tempoMatching = true,
        maximumTempoAdjustmentPercent = 8f,
        skipsQuietOpening = true,
        minimumAnalysisConfidence = 0.42f,
    )

    @Test fun flatSignalsPickTheBeatNearestTheTarget() {
        val outgoing = track(bpm = 120.0, durationSeconds = 200, regionStartMs = 168_000)
        val incoming = track(bpm = 120.0, durationSeconds = 200, regionStartMs = 0)

        val plan = AutoMixTransitionPlanner.plan(options, 200_000, 200_000, BeatNetPairAnalysis(outgoing, incoming))

        // Eight bars of four beats at 120 BPM is sixteen seconds, and the outgoing side starts one
        // transition before the end, on a beat.
        assertEquals(16_000L, plan?.durationMs)
        assertEquals(184_000L, plan?.outgoingStartMs)
        assertEquals(0L, plan?.incomingStartMs)
        assertEquals(1f, plan?.outgoingEndRate)
        assertEquals(1f, plan?.incomingStartRate)
    }

    @Test fun lowConfidenceHasNoPlan() {
        val outgoing = track(bpm = 120.0, durationSeconds = 200, regionStartMs = 168_000, confidence = 0.2)
        val incoming = track(bpm = 120.0, durationSeconds = 200, regionStartMs = 0)

        assertNull(AutoMixTransitionPlanner.plan(options, 200_000, 200_000, BeatNetPairAnalysis(outgoing, incoming)))
    }

    @Test fun incomingTempoIsAlignedAcrossOctavesAndBounded() {
        fun rates(incomingBpm: Double, maximumTempoAdjustmentPercent: Float = 8f): SmartAutoMixPlan? =
            AutoMixTransitionPlanner.plan(
                options.copy(maximumTempoAdjustmentPercent = maximumTempoAdjustmentPercent), 200_000, 200_000,
                BeatNetPairAnalysis(track(120.0, 200, 168_000), track(incomingBpm, 200, 0)),
            )

        // Double time is the same tempo: nothing to correct.
        assertEquals(1f, rates(240.0)?.incomingStartRate)
        // Within the allowed adjustment the incoming track is slowed to meet the outgoing one.
        assertEquals((120.0 / 126.0).toFloat(), rates(126.0)?.incomingStartRate)
        // Too far apart: the correction stops at the ceiling instead of being abandoned.
        assertEquals(0.92f, rates(140.0)?.incomingStartRate!!, 1e-6f)
        // The ceiling itself is the setting.
        assertEquals(0.97f, rates(140.0, maximumTempoAdjustmentPercent = 3f)?.incomingStartRate!!, 1e-6f)
    }

    @Test fun aQuietOpeningIsSkippedWhenAsked() {
        val outgoing = track(bpm = 120.0, durationSeconds = 200, regionStartMs = 168_000)
        val incoming = track(bpm = 120.0, durationSeconds = 200, regionStartMs = 0, quietOpeningSeconds = 2)
        val pair = BeatNetPairAnalysis(outgoing, incoming)

        val skipping = AutoMixTransitionPlanner.plan(options, 200_000, 200_000, pair)
        val keeping = AutoMixTransitionPlanner.plan(options.copy(skipsQuietOpening = false), 200_000, 200_000, pair)

        assertTrue("a quiet opening must not be the incoming start", (skipping?.incomingStartMs ?: 0L) > 0L)
        assertTrue("the plan must stay inside the analysed window", (keeping?.incomingStartMs ?: -1L) in 0L..16_000L)
    }

    @Test fun beatsAndDownbeatsBecomeOneBoundaryList() {
        val analysis = BeatNetTrackAnalysis(
            bpm = 120.0,
            confidence = 1.0,
            beatsMs = longArrayOf(0, 500, 1_000),
            downbeatsMs = longArrayOf(10, 1_000),
        )

        val candidates = AutoMixSignalMetrics.beatCandidates(analysis)

        // The downbeat ten milliseconds after the first beat is the same boundary, and the one that
        // coincides with a beat is not counted twice.
        assertEquals(listOf(0.0, 0.5, 1.0), candidates.map { it.time })
        assertEquals(listOf(0, 1, 2), candidates.map { it.index })
    }

    @Test fun contentDurationIntegratesTheRateCurve() {
        assertEquals(10.4, tempoContentSeconds(10.0, 1.0, 1.08), 1e-9)
        assertEquals(5.075, tempoContentSeconds(10.0, 1.0, 1.08, through = 0.5), 1e-9)
        assertEquals(10.0, tempoContentSeconds(10.0, 1.0, 1.0), 1e-9)
    }

    @Test fun equalPowerGainsKeepThePowerConstant() {
        for (step in 0..10) {
            val (outgoing, incoming) = equalPowerGains(step / 10.0)
            assertEquals(1.0, outgoing * outgoing + incoming * incoming, 1e-9)
        }
    }

    /** A track at [bpm] whose window starts at [regionStartMs]; flat signals unless a quiet opening is asked for. */
    private fun track(
        bpm: Double,
        durationSeconds: Int,
        regionStartMs: Long,
        confidence: Double = 0.9,
        quietOpeningSeconds: Int = 0,
    ): BeatNetTrackAnalysis {
        val beatMs = (60_000 / bpm).toLong()
        val beats = (0 until durationSeconds * 1_000 / beatMs).map { it * beatMs }.toLongArray()
        val frames = 1_600
        val quietFrames = quietOpeningSeconds * 50
        return BeatNetTrackAnalysis(
            bpm = bpm,
            confidence = confidence,
            beatsMs = beats,
            downbeatsMs = beats.filterIndexed { index, _ -> index % 4 == 0 }.toLongArray(),
            signals = AutoMixWindowSignals(
                regionStartMs = regionStartMs,
                energy = FloatArray(frames) { index -> if (index < quietFrames) 0.05f else 0.6f },
                loudnessDb = FloatArray(frames) { -8f },
                low = FloatArray(frames) { 0.3f },
                mid = FloatArray(frames) { 0.4f },
                high = FloatArray(frames) { 0.3f },
                novelty = FloatArray(frames) { 0f },
            ),
        )
    }
}

package com.ljyh.mei.playback.automix

import kotlin.math.log10
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The whole-song coarse loudness curve (A12): BeatNet's 20*log10(rms) on a 20 ms frame grid,
 * derived from the PCM the structure scan already decoded.
 */
class AutoMixLoudnessCurveTest {
    private val sampleRate = AutoMixMelFrontend.SAMPLE_RATE
    private val hop = (sampleRate * AutoMixLoudnessCurve.FRAME_SECONDS).toInt()

    @Test
    fun silenceHitsTheFloorAndTheCurveRunsAtTheBeatNetFrameStep() {
        val curve = AutoMixLoudnessCurve.samples(FloatArray(sampleRate * 2), sampleRate)

        assertEquals(100, curve.size)
        assertEquals(0.0, curve.first().songTime, 1e-12)
        assertEquals(1.98, curve.last().songTime, 1e-12)
        assertTrue(curve.all { it.value == -120.0 })
    }

    @Test
    fun framesMeasureRmsInDecibelsLikeBeatNet() {
        // constant 0.25 -> 20*log10(0.25) = -12.04 dB
        val curve = AutoMixLoudnessCurve.samples(FloatArray(hop * 100) { 0.25f }, sampleRate)
        val expected = 20.0 * log10(0.25)
        assertEquals(expected, curve[50].value, 0.01)
        assertEquals(50 * 0.02, curve[50].songTime, 1e-12)
        // full-scale constant -> 0 dB
        val full = AutoMixLoudnessCurve.samples(FloatArray(hop * 20) { 1f }, sampleRate)
        assertEquals(0.0, full[10].value, 0.02)
    }

    @Test
    fun aQuietTailShowsUpAtTheRightSongTime() {
        // 3 s: amplitude 0.1 (-20 dB) for 2 s, then 0.001 (-60 dB) for 1 s
        val audio = FloatArray(150 * hop) { index -> if (index < 100 * hop) 0.1f else 0.001f }
        val curve = AutoMixLoudnessCurve.samples(audio, sampleRate)

        assertEquals(150, curve.size)
        assertEquals(20.0 * log10(0.1), curve[50].value, 0.05)
        assertEquals(20.0 * log10(0.001), curve[125].value, 0.1)
        // the 64 ms RMS window straddles the 2 s boundary
        assertTrue(curve[101].value < curve[99].value)
    }

    @Test
    fun emptyOrSubFrameAudioYieldsNoCurve() {
        assertTrue(AutoMixLoudnessCurve.samples(FloatArray(0), sampleRate).isEmpty())
        assertTrue(AutoMixLoudnessCurve.samples(FloatArray(hop - 1), sampleRate).isEmpty())
    }
}

package com.ljyh.mei.playback.automix

import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins AutoMixReverb2 to the And-Mix apple-schedule/reverb_stereo.c reference
 * (AUReverb2): Darwin random draws, prime ring lengths per sample rate, the
 * decay/mix state and the finite, decaying impulse response.
 */
class AutoMixReverb2Test {
    private fun energy(buffer: FloatArray, from: Int, to: Int): Double {
        var sum = 0.0
        for (index in from until to) sum += buffer[index] * buffer[index].toDouble()
        return sum
    }

    @Test
    fun darwinDrawsMatchTheReference() {
        val draws = AutoMixReverb2.draws(12345)
        assertEquals(14, draws.size)
        assertEquals(
            listOf(383100999, 858300821, 357768173, 455528251, 133005921, 116285904),
            draws.take(6),
        )
    }

    @Test
    fun ringLengthsMatchTheCoreAudioReference() {
        val expected = linkedMapOf(
            44100.0 to intArrayOf(443, 487, 557, 613, 701, 769, 877, 997, 1103, 1277, 1427, 1621, 1801, 2029, 2287, 2647),
            48000.0 to intArrayOf(487, 541, 607, 673, 757, 839, 947, 1087, 1201, 1399, 1553, 1777, 1973, 2213, 2503, 2887),
            22050.0 to intArrayOf(223, 241, 277, 307, 347, 389, 433, 499, 557, 641, 719, 811, 907, 1019, 1151, 1327),
        )
        val draws = AutoMixReverb2.draws(12345)
        for ((rate, want) in expected) {
            val out = IntArray(AutoMixReverb2.DELAY_COUNT)
            AutoMixReverb2.reverbLengths(out, rate, 0.01f, 0.06f, draws)
            assertArrayEquals("rate " + rate, want, out)
            for (index in 1 until out.size) {
                assertTrue("lengths must increase", out[index] > out[index - 1])
            }
        }
    }

    @Test
    fun ringLengthsScaleWithTheSampleRate() {
        val at44100 = IntArray(AutoMixReverb2.DELAY_COUNT)
        val at48000 = IntArray(AutoMixReverb2.DELAY_COUNT)
        val draws = AutoMixReverb2.draws(1)
        AutoMixReverb2.reverbLengths(at44100, 44100.0, 0.008f, 0.05f, draws)
        AutoMixReverb2.reverbLengths(at48000, 48000.0, 0.008f, 0.05f, draws)
        for (index in 0 until AutoMixReverb2.DELAY_COUNT) {
            val ratio = at48000[index].toDouble() / at44100[index]
            val expectedRatio = 48000.0 / 44100.0
            assertTrue(
                "ring " + index + " ratio " + ratio + " vs " + expectedRatio,
                abs(ratio - expectedRatio) < expectedRatio * 0.03,
            )
        }
    }

    @Test
    fun impulseResponseIsFiniteAndDecays() {
        val rate = 44100.0
        val frames = (rate * 3.0).toInt()
        val left = FloatArray(frames)
        val right = FloatArray(frames)
        left[0] = 1f
        right[0] = 1f
        val outLeft = FloatArray(frames)
        val outRight = FloatArray(frames)

        val reverb = AutoMixReverb2(rate)
        reverb.initialize(
            minimumDelay = 0.008f,
            maximumDelay = 0.05f,
            seed = 1,
            lowDecay = 2.0f,
            highDecay = 1.0f,
            wetPercent = 100f,
            gainDb = 0f,
        )
        reverb.render(left, right, outLeft, outRight, frames)

        for (index in 0 until frames) {
            assertTrue("left NaN/inf at " + index, outLeft[index].isFinite())
            assertTrue("right NaN/inf at " + index, outRight[index].isFinite())
        }
        val early = energy(outLeft, (rate * 0.05).toInt(), (rate * 0.5).toInt())
        val late = energy(outLeft, (rate * 2.0).toInt(), frames)
        assertTrue("early tail energy " + early, early > 1e-4)
        assertTrue("late " + late + " vs early " + early, late > 0.0)
        assertTrue("late " + late + " should be well below early " + early, late < early * 0.05)
    }

    @Test
    fun wetPercentZeroLeavesTheDrySignalUntouched() {
        val rate = 44100.0
        val frames = 128
        val left = FloatArray(frames) { 0.5f + it * 0.001f }
        val right = FloatArray(frames) { -0.25f - it * 0.001f }
        val outLeft = FloatArray(frames)
        val outRight = FloatArray(frames)
        val reverb = AutoMixReverb2(rate)
        reverb.initialize(0.008f, 0.05f, 1, 2.0f, 1.0f, wetPercent = 0f, gainDb = 0f)
        reverb.render(left, right, outLeft, outRight, frames)
        for (index in 0 until frames) {
            assertEquals(left[index], outLeft[index], 1e-6f)
            assertEquals(right[index], outRight[index], 1e-6f)
        }
    }

    @Test
    fun bypassCopiesTheInputWithoutTouchingTheState() {
        val frames = 32
        val left = FloatArray(frames) { it * 0.01f }
        val right = FloatArray(frames) { -it * 0.01f }
        val outLeft = FloatArray(frames)
        val outRight = FloatArray(frames)
        val reverb = AutoMixReverb2(44100.0)
        val ok = reverb.processBlock(
            left, right, outLeft, outRight, frames,
            bypass = true, generation = 7,
            minimumDelay = 0.008f, maximumDelay = 0.05f, seed = 1,
            lowDecay = 2f, highDecay = 1f, wetPercent = 100f, gainDb = 0f,
        )
        assertTrue(ok)
        assertArrayEquals(left, outLeft, 0f)
        assertArrayEquals(right, outRight, 0f)
        // bypass does not consume the pending generation: the reverb is still unprepared
        assertTrue(!reverb.isInitialized)
    }

    @Test
    fun processBlockPreparesAndStaysFiniteOnNoise() {
        val rate = 48000.0
        val frames = 4096
        val left = FloatArray(frames) { index -> ((index * 37) % 100 - 50) / 50f * 0.3f }
        val right = FloatArray(frames) { index -> ((index * 53) % 100 - 50) / 50f * 0.3f }
        val outLeft = FloatArray(frames)
        val outRight = FloatArray(frames)
        val reverb = AutoMixReverb2(rate)
        val ok = reverb.processBlock(
            left, right, outLeft, outRight, frames,
            bypass = false, generation = 0,
            minimumDelay = 0.008f, maximumDelay = 0.05f, seed = 2,
            lowDecay = 3.0f, highDecay = 2.0f, wetPercent = 60f, gainDb = 1.0f,
        )
        assertTrue(ok)
        assertTrue(reverb.isInitialized)
        for (index in 0 until frames) {
            assertTrue(outLeft[index].isFinite())
            assertTrue(outRight[index].isFinite())
        }
        assertEquals(0.6f, reverb.wetFraction, 1e-6f)
        // ring lengths are allocated as the next power of two of the prime length
        val lengths = reverb.ringFrames
        val seconds = reverb.ringSeconds
        for (index in 0 until AutoMixReverb2.DELAY_COUNT) {
            assertEquals(lengths[index] / rate, seconds[index], 1e-12)
        }
    }
}

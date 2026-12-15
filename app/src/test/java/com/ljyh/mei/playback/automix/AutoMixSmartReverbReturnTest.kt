package com.ljyh.mei.playback.automix

import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the smart reverb return (And-Mix apple-schedule/smart_reverb_return.c):
 * AUReverb2 -> wet recovery -> HP2 (10 Hz) -> LP2 (22 kHz) -> Gain4 + dry.
 */
class AutoMixSmartReverbReturnTest {
    private val defaults = AutoMixSmartReverbDefaults()

    private fun energy(buffer: FloatArray, from: Int, to: Int): Double {
        var sum = 0.0
        for (index in from until to) sum += buffer[index] * buffer[index].toDouble()
        return sum
    }

    @Test
    fun defaultsMatchTheCatalogueValues() {
        assertEquals(0.0f, defaults.wetPercent, 0f)
        assertEquals(1.0f, defaults.gainDb, 0f)
        assertEquals(0.008f, defaults.minimumDelay, 0f)
        assertEquals(0.05f, defaults.maximumDelay, 0f)
        assertEquals(1.0f, defaults.lowDecay, 0f)
        assertEquals(0.5f, defaults.highDecay, 0f)
        assertEquals(1.0f, defaults.seed, 0f)
    }

    @Test
    fun wetZeroReturnsTheDrySignalOnly() {
        val rate = 44100.0
        val frames = 256
        val returnStage = AutoMixSmartReverbReturn(rate)
        val sample = AutoMixSmartReverbSample(
            reverb = defaults.copy(wetPercent = 0f),
            sendGain = 1f,
            returnGain = 1f,
        )
        val sendLeft = FloatArray(frames)
        val sendRight = FloatArray(frames)
        val dryLeft = FloatArray(frames) { 0.25f * sin(it * 0.1).toFloat() }
        val dryRight = FloatArray(frames) { -0.2f * sin(it * 0.11).toFloat() }
        val outLeft = FloatArray(frames)
        val outRight = FloatArray(frames)

        assertTrue(returnStage.processReturn(sample, sendLeft, sendRight, dryLeft, dryRight, outLeft, outRight, frames))
        for (index in 0 until frames) {
            assertEquals(dryLeft[index], outLeft[index], 1e-6f)
            assertEquals(dryRight[index], outRight[index], 1e-6f)
        }
    }

    @Test
    fun wetFullEmitsAFiniteDecayingFilteredTail() {
        val rate = 44100.0
        val frames = (rate * 3.0).toInt()
        val returnStage = AutoMixSmartReverbReturn(rate)
        val sample = AutoMixSmartReverbSample(
            reverb = defaults.copy(wetPercent = 100f, lowDecay = 2.0f, highDecay = 1.0f, gainDb = 0f),
            sendGain = 1f,
            returnGain = 1f,
        )
        val sendLeft = FloatArray(frames)
        val sendRight = FloatArray(frames)
        sendLeft[0] = 1f
        sendRight[0] = 1f
        val dryLeft = FloatArray(frames)
        val dryRight = FloatArray(frames)
        val outLeft = FloatArray(frames)
        val outRight = FloatArray(frames)

        assertTrue(returnStage.processReturn(sample, sendLeft, sendRight, dryLeft, dryRight, outLeft, outRight, frames))
        for (index in 0 until frames) {
            assertTrue("left " + index, outLeft[index].isFinite())
            assertTrue("right " + index, outRight[index].isFinite())
        }
        val early = energy(outLeft, (rate * 0.05).toInt(), (rate * 0.5).toInt())
        val late = energy(outLeft, (rate * 2.0).toInt(), frames)
        assertTrue("early tail energy " + early, early > 1e-6)
        assertTrue("late " + late + " vs early " + early, late < early * 0.05)
    }

    @Test
    fun processFiltersTheInputIntoTheDryPath() {
        val rate = 44100.0
        // 1 s: the 10 Hz HP2 takes ~16 ms to settle its DC offset, so the DC check
        // looks at the second half of the block.
        val frames = 44100
        val inputLeft = FloatArray(frames) { index -> (0.4f * sin(2.0 * Math.PI * 220.0 * index / rate)).toFloat() }
        val inputRight = FloatArray(frames) { index -> (0.4f * sin(2.0 * Math.PI * 330.0 * index / rate)).toFloat() }
        val reference = AutoMixSmartReverbReturn(rate)
        val (dryLeft, dryRight) = reference.filterInput(inputLeft, inputRight, frames)

        val returnStage = AutoMixSmartReverbReturn(rate)
        val sample = AutoMixSmartReverbSample(
            reverb = defaults.copy(wetPercent = 100f),
            sendGain = 0f,
            returnGain = 0f,
        )
        val outLeft = FloatArray(frames)
        val outRight = FloatArray(frames)
        assertTrue(returnStage.process(sample, inputLeft, inputRight, outLeft, outRight, frames))

        for (index in 0 until frames) {
            assertEquals("dry left " + index, dryLeft[index], outLeft[index], 1e-5f)
            assertEquals("dry right " + index, dryRight[index], outRight[index], 1e-5f)
        }
        // HP2 removes any DC offset; after the ~16 ms settling the second half is centred
        var sum = 0.0
        for (index in frames / 2 until frames) sum += dryLeft[index]
        val mean = sum / (frames / 2)
        assertTrue("mean " + mean, abs(mean) < 1e-3)
    }

    @Test
    fun processStaysFiniteOnNoiseAndUsesTheSendCallback() {
        val rate = 48000.0
        val frames = 2048
        val inputLeft = FloatArray(frames) { index -> ((index * 37) % 100 - 50) / 50f * 0.3f }
        val inputRight = FloatArray(frames) { index -> ((index * 53) % 100 - 50) / 50f * 0.3f }
        val outLeft = FloatArray(frames)
        val outRight = FloatArray(frames)
        val returnStage = AutoMixSmartReverbReturn(rate)
        val sample = AutoMixSmartReverbSample(
            reverb = defaults.copy(wetPercent = 80f, lowDecay = 2.5f, highDecay = 1.5f),
            sendGain = 1f,
            returnGain = 0.8f,
        )
        var calls = 0
        val ok = returnStage.process(
            sample = sample,
            inputLeft = inputLeft,
            inputRight = inputRight,
            outputLeft = outLeft,
            outputRight = outRight,
            frames = frames,
            songTime = 10.0,
            sendGainAt = { time ->
                calls++
                if (time < 10.02) 1f else 0.25f
            },
        )
        assertTrue(ok)
        assertEquals(frames, calls)
        for (index in 0 until frames) {
            assertTrue(outLeft[index].isFinite())
            assertTrue(outRight[index].isFinite())
        }
        // the reverb ring lengths are the catalogue 0.008..0.05 s at 48 kHz
        val lengths = returnStage.reverbDelayFrames
        assertEquals(16, lengths.size)
        for (index in 1 until lengths.size) assertTrue(lengths[index] > lengths[index - 1])
    }
}

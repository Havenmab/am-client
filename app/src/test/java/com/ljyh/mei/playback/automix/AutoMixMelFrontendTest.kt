package com.ljyh.mei.playback.automix

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the Kotlin mel front-end to the Python reference (model-conversion/mel_frontend.py) used to
 * calibrate it against the models' in-graph normalizer. The fixture is the first five seconds of a
 * real preview at 24 kHz, rendered by the Python front-end into a [frames, 256] dB matrix.
 */
class AutoMixMelFrontendTest {
    private fun floats(name: String): FloatArray {
        val stream = javaClass.classLoader!!.getResourceAsStream("automix/$name")
            ?: error("missing test resource $name")
        val bytes = stream.readBytes()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { buffer.float }
    }

    @Test
    fun matchesThePythonReference() {
        val audio = floats("mel_audio_5s.f32")
        val expected = floats("mel_expected_5s.f32")

        val actual = AutoMixMelFrontend.mel(audio, 256)

        assertEquals(101 * 256, expected.size)
        assertEquals(expected.size, actual.size)
        var maxDiff = 0f
        var at = -1
        for (index in actual.indices) {
            val diff = abs(actual[index] - expected[index])
            if (diff > maxDiff) {
                maxDiff = diff
                at = index
            }
        }
        assertTrue(
            "max mel diff " + maxDiff + " at frame " + (at / 256) + " mel " + (at % 256),
            maxDiff < 0.05f,
        )
        // the frame count mirrors the reference: 1 + samples / hop at 24 kHz
        assertEquals(101, AutoMixMelFrontend.frameCount(audio.size))
    }

    @Test
    fun resampleKeepsLengthAndEndpoints() {
        val input = FloatArray(44_100) { it / 44_100f }
        val output = AutoMixMelFrontend.resample(input, 44_100, 24_000)

        assertEquals(24_000, output.size)
        assertEquals(input.first(), output.first(), 1e-6f)
        assertEquals(input.last(), output.last(), 1e-4f)
    }
}

package com.ljyh.mei.playback.automix

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class AutoMixTimePitchAudioProcessorTest {
    private val format = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)

    @Test
    fun unitySpeedIsABitExactPassThrough() {
        val processor = AutoMixTimePitchAudioProcessor()
        assertEquals(format, processor.configure(format))
        val input = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        input.putShort(1000).putShort(-1000).putShort(12345).putShort(-23456).flip()
        val expected = ByteArray(8).also { input.duplicate().get(it) }
        input.rewind()

        processor.queueInput(input)
        val output = processor.getOutput()
        val actual = ByteArray(output.remaining()).also { output.get(it) }

        assertFalse(processor.isEngaged)
        assertArrayEquals(expected, actual)
    }

    @Test
    fun firstNonUnityRateEngagesThePitchEngineAndMapsDurations() {
        val processor = AutoMixTimePitchAudioProcessor()
        processor.configure(format)
        processor.setSpeed(2f)
        // The first block only builds the 7/8-window warmup history; the next block starts the
        // stretcher (TahoePitchWarmup shouldStartPitch). Two windows of silence are enough.
        val first = ByteBuffer.allocateDirect(4096 * 2 * 2).order(ByteOrder.nativeOrder())
        processor.queueInput(first)
        val second = ByteBuffer.allocateDirect(4096 * 2 * 2).order(ByteOrder.nativeOrder())
        processor.queueInput(second)

        assertTrue(processor.isEngaged)
        // Steady-state mapping follows measured engine consumption rather than the requested
        // speed during the initial warmup block (which passes through 1:1).
        repeat(28) {
            processor.queueInput(ByteBuffer.allocateDirect(4096 * 2 * 2).order(ByteOrder.nativeOrder()))
            processor.getOutput()
        }
        val mediaUs = processor.mediaDurationForPlayoutUs(1_000_000L)
        assertTrue("stretched media duration expected near 2 s, got $mediaUs", mediaUs in 1_850_000L..2_150_000L)
        val playoutUs = processor.getDurationAfterProcessorApplied(1_000_000L)
        assertTrue("inverse playout duration expected near 0.5 s, got $playoutUs", playoutUs in 465_000L..535_000L)
    }
}

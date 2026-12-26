package com.ljyh.mei.playback

import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import com.ljyh.mei.playback.automix.AutoMixTimePitchAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Clock/position mapping tests for [AutoMixTimePitchAudioProcessor].
 *
 * Directions verified against Media3 1.11.1 DefaultAudioSink / SonicAudioProcessor:
 * - applyPlaybackParameters return value is the checkpoint speed used by Media3's
 *   Util.getMediaDurationForPlayoutDuration(playoutUs, speed) -> playout * speed.
 * - mediaDurationForPlayoutUs (AudioProcessorChain.getMediaDuration) maps playout -> media.
 * - getDurationAfterProcessorApplied maps media -> playout (the inverse direction).
 */
@OptIn(UnstableApi::class)
class AutoMixTimePitchClockTest {
    private val format16Stereo = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)

    @Test
    fun passthroughOnlySixChannel16BitReturnsDefaultAndByteExactOutput() {
        val format = AudioProcessor.AudioFormat(48_000, 6, C.ENCODING_PCM_16BIT)
        val processor = AutoMixTimePitchAudioProcessor()
        processor.configure(format)
        assertTrue(processor.isPassthroughOnly)
        assertFalse(processor.isStretchingActive)

        val returned = processor.applyPlaybackParameters(PlaybackParameters(1.5f, 1f))
        assertEquals(1.0f, returned.speed, 0.0f)
        assertEquals(1.0f, returned.pitch, 0.0f)
        assertEquals(PlaybackParameters.DEFAULT, returned)

        for (block in 0 until 4) {
            val input = pcm16Sine(1_500, 6, 48_000, block * 1_500L)
            val expected = inputBytes(input)
            processor.queueInput(input)
            val output = drainAllOutput(processor)
            assertEquals(expected.size.toLong(), output.size.toLong())
            assertArrayEquals(expected, output)
        }
        assertEquals(1_000_000L, processor.mediaDurationForPlayoutUs(1_000_000L))
        assertEquals(1_000_000L, processor.getDurationAfterProcessorApplied(1_000_000L))
    }

    @Test
    fun passthroughOnly24BitStereoReturnsDefaultAndByteExactOutput() {
        val format = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_24BIT)
        val processor = AutoMixTimePitchAudioProcessor()
        processor.configure(format)
        assertTrue(processor.isPassthroughOnly)
        assertFalse(processor.isStretchingActive)
        assertEquals(PlaybackParameters.DEFAULT, processor.applyPlaybackParameters(PlaybackParameters(1.5f)))

        for (block in 0 until 3) {
            val frames = 1_001
            val input = ByteBuffer.allocateDirect(frames * 6).order(ByteOrder.nativeOrder())
            for (i in 0 until frames * 6) {
                input.put(((i * 37 + block * 13) and 0xFF).toByte())
            }
            input.flip()
            val expected = inputBytes(input)
            processor.queueInput(input)
            val output = drainAllOutput(processor)
            assertEquals(expected.size.toLong(), output.size.toLong())
            assertArrayEquals(expected, output)
        }
    }

    @Test
    fun warmupPassThroughAtNonUnitySpeedReportsDefaultAndIdentityDuration() {
        val processor = AutoMixTimePitchAudioProcessor()
        processor.configure(format16Stereo)
        assertFalse(processor.isPassthroughOnly)
        assertFalse(processor.isStretchingActive)

        val returned = processor.applyPlaybackParameters(PlaybackParameters(1.25f))
        assertEquals(PlaybackParameters.DEFAULT, returned)
        assertFalse(processor.isStretchingActive)

        // Below the 7/8 window (3584 frames at 48 kHz) warmup threshold: strict 1:1 pass-through.
        val input = pcm16Sine(2_048, 2, 48_000, 0L)
        val expected = inputBytes(input)
        processor.queueInput(input)
        val output = drainAllOutput(processor)

        assertFalse(processor.isStretchingActive)
        assertFalse(processor.isEngaged)
        assertEquals(expected.size.toLong(), output.size.toLong())
        assertArrayEquals(expected, output)
        assertEquals(50_000L, processor.mediaDurationForPlayoutUs(50_000L))
        assertEquals(50_000L, processor.getDurationAfterProcessorApplied(50_000L))
    }

    @Test
    fun constantSpeed125SteadyStateDurationsMatchRealStretchDirectionAndRatio() {
        val processor = AutoMixTimePitchAudioProcessor()
        processor.configure(format16Stereo)
        processor.applyPlaybackParameters(PlaybackParameters(1.25f))

        var inputFrames = 0L
        var outputFrames = 0L
        // 6 seconds of 40 ms blocks.
        for (block in 0 until 150) {
            processor.queueInput(pcm16Sine(1_920, 2, 48_000, inputFrames))
            inputFrames += 1_920
            val out = drainAllOutput(processor)
            outputFrames += out.size / 4L
        }

        assertTrue(processor.isStretchingActive)
        val steadyParams = processor.applyPlaybackParameters(PlaybackParameters(1.25f))
        assertEquals(1.25f, steadyParams.speed, 0.05f)
        assertEquals(1.0f, steadyParams.pitch, 0.0f)

        // Over the whole post-flush run (including ~75 ms 1:1 warmup) playout is shorter than media.
        val totalMediaUs = inputFrames * 1_000_000L / 48_000L
        val totalOutputUs = outputFrames * 1_000_000L / 48_000L
        assertTrue("playout duration must be shorter than input media at speed 1.25", totalOutputUs < totalMediaUs)

        // AudioProcessorChain.getMediaDuration: playout -> media (~1.25x).
        val mediaForOneSecPlayout = processor.mediaDurationForPlayoutUs(1_000_000L)
        assertEquals(1_250_000.0, mediaForOneSecPlayout.toDouble(), 75_000.0)
        assertTrue(mediaForOneSecPlayout > 1_000_000L)

        // AudioProcessor.getDurationAfterProcessorApplied: media -> playout (~0.8x).
        val playoutForOneSecMedia = processor.getDurationAfterProcessorApplied(1_000_000L)
        assertEquals(800_000.0, playoutForOneSecMedia.toDouble(), 50_000.0)
        assertTrue(playoutForOneSecMedia < 1_000_000L)

        // Round-trip consistency between the two inverse directions.
        val roundTripMedia = processor.mediaDurationForPlayoutUs(playoutForOneSecMedia)
        assertEquals(1_000_000.0, roundTripMedia.toDouble(), 25_000.0)
    }

    @Test
    fun pitchRateLaneRateOverridesFixedSpeedFieldInClockMapping() {
        val state = AutoMixEffectState().apply {
            pitchRateLane = AutoMixRateLane(
                songStartSec = 0.0,
                songEndSec = 100.0,
                startRate = 1.4,
                endRate = 1.4,
                steps = listOf(AutoMixRateStep(0.0, 100.0, 1.4f)),
            )
            pitchFallbackRate = 1.4f
        }
        val processor = AutoMixTimePitchAudioProcessor(state)
        processor.configure(format16Stereo)
        // Target PlaybackParameters speed is 1.1, while the published lane asks for 1.4.
        processor.applyPlaybackParameters(PlaybackParameters(1.1f))

        var inputFrames = 0L
        for (block in 0 until 100) {
            processor.queueInput(pcm16Sine(1_920, 2, 48_000, inputFrames))
            inputFrames += 1_920
            drainAllOutput(processor)
        }

        assertTrue(processor.isStretchingActive)
        val mediaForOneSecPlayout = processor.mediaDurationForPlayoutUs(1_000_000L)
        // Must follow the real ~1.4 lane consumption rather than fixed speed=1.1.
        assertEquals(1_400_000.0, mediaForOneSecPlayout.toDouble(), 80_000.0)
        assertTrue(abs(mediaForOneSecPlayout - 1_400_000L) < abs(mediaForOneSecPlayout - 1_100_000L))
        // Sink checkpoint speed also tracks the lane rate (lastRate) rather than 1.1.
        val sinkParams = processor.applyPlaybackParameters(PlaybackParameters(1.1f))
        assertEquals(1.4f, sinkParams.speed, 0.08f)
    }

    @Test
    fun defaultResetAndFlushRestoreUnityPassThroughAndEndOfStreamDrains() {
        val processor = AutoMixTimePitchAudioProcessor()
        processor.configure(format16Stereo)
        processor.applyPlaybackParameters(PlaybackParameters(1.5f))
        var inputFrames = 0L
        for (block in 0 until 80) {
            processor.queueInput(pcm16Sine(1_920, 2, 48_000, inputFrames))
            inputFrames += 1_920
            drainAllOutput(processor)
        }
        assertTrue(processor.isStretchingActive)

        // Transition end resets to DEFAULT: sink speed must immediately be 1.0.
        val resetParams = processor.applyPlaybackParameters(PlaybackParameters.DEFAULT)
        assertEquals(PlaybackParameters.DEFAULT, resetParams)

        processor.flush()
        assertFalse(processor.isEngaged)
        assertFalse(processor.isStretchingActive)
        processor.applyPlaybackParameters(PlaybackParameters.DEFAULT)
        val unityInput = pcm16Sine(1_024, 2, 48_000, 0L)
        val unityExpected = inputBytes(unityInput)
        processor.queueInput(unityInput)
        processor.queueEndOfStream()
        assertFalse(processor.isEnded())
        assertArrayEquals(unityExpected, drainAllOutput(processor))
        assertTrue(processor.isEnded())

        // EOS after re-engaging the stretcher must also terminate cleanly once drained.
        processor.flush()
        processor.applyPlaybackParameters(PlaybackParameters(1.3f))
        inputFrames = 0L
        for (block in 0 until 60) {
            processor.queueInput(pcm16Sine(1_920, 2, 48_000, inputFrames))
            inputFrames += 1_920
            drainAllOutput(processor)
        }
        assertTrue(processor.isStretchingActive)
        processor.queueEndOfStream()
        var guard = 0
        while (!processor.isEnded() && guard++ < 100) {
            drainAllOutput(processor)
        }
        assertTrue(processor.isEnded())
    }

    @Test
    fun floatStereoStretchKeepsDirectionAndRatio() {
        val format = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        val processor = AutoMixTimePitchAudioProcessor()
        processor.configure(format)
        assertFalse(processor.isPassthroughOnly)
        processor.applyPlaybackParameters(PlaybackParameters(1.2f))

        var inputFrames = 0L
        for (block in 0 until 100) {
            processor.queueInput(pcmFloatSine(1_920, 2, 48_000, inputFrames))
            inputFrames += 1_920
            drainAllOutput(processor)
        }

        assertTrue(processor.isStretchingActive)
        assertEquals(1_200_000.0, processor.mediaDurationForPlayoutUs(1_000_000L).toDouble(), 70_000.0)
        assertEquals(833_333.0, processor.getDurationAfterProcessorApplied(1_000_000L).toDouble(), 45_000.0)
    }

    private fun pcm16Sine(frames: Int, channels: Int, sampleRate: Int, startFrame: Long): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(frames * channels * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val value = (sin(2.0 * Math.PI * 440.0 * (startFrame + i) / sampleRate) * 12_000).toInt().toShort()
            for (channel in 0 until channels) buffer.putShort(value)
        }
        buffer.flip()
        return buffer
    }

    private fun pcmFloatSine(frames: Int, channels: Int, sampleRate: Int, startFrame: Long): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(frames * channels * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val value = (sin(2.0 * Math.PI * 440.0 * (startFrame + i) / sampleRate) * 0.4).toFloat()
            for (channel in 0 until channels) buffer.putFloat(value)
        }
        buffer.flip()
        return buffer
    }

    private fun inputBytes(buffer: ByteBuffer): ByteArray {
        val copy = buffer.duplicate()
        val bytes = ByteArray(copy.remaining())
        copy.get(bytes)
        return bytes
    }

    private fun drainAllOutput(processor: AutoMixTimePitchAudioProcessor): ByteArray {
        val result = java.io.ByteArrayOutputStream()
        var guard = 0
        while (guard++ < 1_000) {
            val buffer = processor.getOutput()
            if (!buffer.hasRemaining()) break
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            result.write(bytes)
        }
        return result.toByteArray()
    }

    @Test
    fun laneFallbackRateStretchesUnderDefaultSinkPlaybackParameters() {
        val state = com.ljyh.mei.playback.AutoMixEffectState()
        val processor = AutoMixTimePitchAudioProcessor(state)
        processor.configure(androidx.media3.common.audio.AudioProcessor.AudioFormat(48_000, 2, androidx.media3.common.C.ENCODING_PCM_16BIT))
        state.pitchFallbackRate = 1.5f
        // Warmup blocks (1:1) then steady state — sink PlaybackParameters never leave DEFAULT.
        repeat(4) {
            processor.queueInput(ByteBuffer.allocateDirect(4096 * 2 * 2).order(ByteOrder.nativeOrder()))
            processor.getOutput()
        }
        assertEquals(1.5f, processor.applyPlaybackParameters(PlaybackParameters.DEFAULT).speed, 0.05f)
        assertTrue(processor.isStretchingActive)
        var outBytes = 0L
        repeat(30) {
            processor.queueInput(ByteBuffer.allocateDirect(4096 * 2 * 2).order(ByteOrder.nativeOrder()))
            outBytes += processor.getOutput().remaining()
        }
        assertTrue(processor.isStretchingActive)
        // ~30 blocks of 8192 bytes emitted at 1.5x stretch means ~1.5 media bytes per emitted byte.
        val mediaUs = processor.mediaDurationForPlayoutUs(1_000_000L)
        assertTrue("expected media per playout near 1.5 (got $mediaUs)", mediaUs in 1_380_000L..1_620_000L)
    }
}

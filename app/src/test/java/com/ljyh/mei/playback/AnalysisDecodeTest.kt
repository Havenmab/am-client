package com.ljyh.mei.playback

import android.media.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Multichannel analysis PCM: Dolby Atmos (E-AC-3 JOC) is decoded by the platform decoder into
 * 7.1.4 PCM (12 channels), so the analysis buffer folds it to mono with the same BS.775 downmix the
 * karaoke processor feeds its ONNX model (FL FR FC LFE BL BR SL SR TFL TFR TBL TBR; centre -3 dB,
 * surround -6 dB, height -9 dB, LFE left out, overall 0.5). The E-AC-3 MIME list is what routes
 * those tracks to the cadence-eac3 decoder.
 */
class AnalysisDecodeTest {
    private fun monoOf(channelCount: Int = 12, vararg channels: Float): Float {
        val values = FloatArray(channelCount) { channels.getOrElse(it) { 0f } }
        val buffer = ByteBuffer.allocate(values.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { buffer.putFloat(it) }
        val pcm = BeatNetPcmBuffer(durationMs = 1L)
        pcm.append(
            buffer = buffer,
            offset = 0,
            size = values.size * Float.SIZE_BYTES,
            presentationTimeUs = 0L,
            channels = values.size,
            encoding = AudioFormat.ENCODING_PCM_FLOAT,
            sampleRate = 22_050,
            requestedStartUs = 0L,
            requestedEndUs = 1_000L,
        )
        pcm.finish()
        return pcm.samples[0]
    }

    @Test
    fun frontLeftAndRightAreAveragedAtHalfScale() {
        assertEquals(0.25f, monoOf(12, 1f), 1e-4f)
        assertEquals(0.25f, monoOf(12, 0f, 1f), 1e-4f)
        assertEquals(0.5f, monoOf(12, 1f, 1f), 1e-4f)
    }

    @Test
    fun centreSurroundAndHeightUseBs775WeightsAndLfeIsLeftOut() {
        assertEquals(0.3535f, monoOf(12, 0f, 0f, 1f), 1e-3f)
        assertEquals(0f, monoOf(12, 0f, 0f, 0f, 1f), 1e-6f)
        assertEquals(0.125f, monoOf(12, 0f, 0f, 0f, 0f, 1f), 1e-4f)
        assertEquals(0.0875f, monoOf(12, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f), 1e-4f)
        assertEquals(0.6035f, monoOf(12, 1f, 0f, 1f), 1e-3f)
    }

    @Test
    fun fivePointOneLayoutUsesTheSameSurroundWeights() {
        // 5.1: FL FR FC LFE BL BR
        assertEquals(0f, monoOf(6, 0f, 0f, 0f, 1f), 1e-6f)
        assertEquals(0.125f, monoOf(6, 0f, 0f, 0f, 0f, 1f), 1e-4f)
        assertEquals(0.125f, monoOf(6, 0f, 0f, 0f, 0f, 0f, 1f), 1e-4f)
    }

    @Test
    fun atmosMimeTypesRouteToTheEac3Decoder() {
        assertTrue(isEac3Mime("audio/eac3-joc"))
        assertTrue(isEac3Mime("audio/eac3"))
        assertTrue(isEac3Mime("audio/eac-3"))
        assertTrue(isEac3Mime("audio/ac3"))
        assertTrue(isEac3Mime("audio/ac-3"))
        assertTrue(isEac3Mime("audio/EAC-3"))
        assertFalse(isEac3Mime("audio/mp4a-latm"))
        assertFalse(isEac3Mime("audio/alac"))
        assertFalse(isEac3Mime("audio/flac"))
    }
}

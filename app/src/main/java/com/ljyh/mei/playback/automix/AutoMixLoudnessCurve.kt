package com.ljyh.mei.playback.automix

import dev.amautomix.automix.model.LoudnessSample
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Whole-song loudness curve from decoded mono PCM on a 50 fps grid.
 *
 * A frame's loudness is `20 * log10(rms)` over a ~64 ms RMS window, with a 20 ms frame step and
 * no analysis window. The RMS window is centred on the frame time `i * 0.02 s`; the energy is
 * divided by the full window length even at the edges, the RMS floor is 1e-6 and the dB floor is
 * -120 dB.
 *
 * [SAMPLE_RATE] is the default input rate. [samples] accepts any rate and derives the hop and
 * window from it, so local files decoded at 22.05 kHz produce 20 ms frames (hop 441, window 1411)
 * without resampling.
 */
internal object AutoMixLoudnessCurve {
    const val SAMPLE_RATE: Int = 24_000
    const val FRAME_SECONDS: Double = 0.02
    private const val WINDOW_SECONDS: Double = 0.064
    private const val SILENCE_RMS: Float = 1e-6f
    private const val FLOOR_DB: Float = -120f

    /** Frame i is centred at `i * FRAME_SECONDS`; the returned list is in ascending song time. */
    fun samples(
        audio: FloatArray,
        sampleRate: Int = SAMPLE_RATE,
    ): List<LoudnessSample> {
        if (audio.isEmpty() || sampleRate <= 0) return emptyList()
        val hop = max(1, (sampleRate * FRAME_SECONDS).roundToInt())
        val window = max(1, (sampleRate * WINDOW_SECONDS).roundToInt())
        val frames = audio.size / hop
        if (frames <= 0) return emptyList()
        val result = ArrayList<LoudnessSample>(frames)
        for (frame in 0 until frames) {
            val start = frame * hop - window / 2
            val from = max(0, start)
            val to = minOf(audio.size, start + window)
            var energy = 0.0
            for (index in from until to) {
                val sample = audio[index].toDouble()
                energy += sample * sample
            }
            val rms = sqrt(energy / window).toFloat()
            val db = max(20f * log10(max(rms, SILENCE_RMS)), FLOOR_DB)
            result.add(LoudnessSample(db.toDouble(), frame * FRAME_SECONDS))
        }
        return result
    }
}

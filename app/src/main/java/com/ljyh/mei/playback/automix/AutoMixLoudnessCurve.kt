package com.ljyh.mei.playback.automix

import dev.amautomix.automix.model.LoudnessSample
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Coarse whole-song loudness curve from decoded mono PCM on the BeatNet 50 fps grid.
 *
 * BeatNet's 32 s window analysis measures loudness as `20 * log10(rms)` of the raw samples over a
 * ~64 ms frame (BeatNetFeatureExtractor.FRAME_SIZE = 1411 at 22.05 kHz, hop 441 = 20 ms, no
 * window). The A12 gap is that the outgoing loudness gate and the incoming trailing-loudness
 * ratio only see samples inside those 32 s windows, so candidates outside them pass as "no data".
 * The structure scan already decodes the whole song (up to 299 s) at 24 kHz; this derives the same
 * quantity from that audio on the same 20 ms frame step, so a full-song map can feed the same
 * LoudnessModel functions without decoding the audio again.
 *
 * The RMS window is 64 ms (1536 samples at 24 kHz), centred on the frame time `i * 0.02 s`; the
 * energy is divided by the full window length even at the edges (as BeatNet does), the RMS floor
 * is 1e-6 and the dB floor is -120 dB.
 */
internal object AutoMixLoudnessCurve {
    const val FRAME_SECONDS: Double = 0.02
    private const val WINDOW_SECONDS: Double = 0.064
    private const val SILENCE_RMS: Float = 1e-6f
    private const val FLOOR_DB: Float = -120f

    /** Frame i is centred at `i * FRAME_SECONDS`; the returned list is in ascending song time. */
    fun samples(
        audio: FloatArray,
        sampleRate: Int = AutoMixMelFrontend.SAMPLE_RATE,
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

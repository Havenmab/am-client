package com.ljyh.mei.playback.automix

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** The four instrument activity rows the InstrumentActivity model predicts. */
enum class AutoMixInstrument { VOCALS, DRUMS, BASS, OTHERS }

/** A significant-vocal interval in song seconds, half-open: [startSeconds, endSeconds). */
data class AutoMixVocalInterval(
    val startSeconds: Double,
    val endSeconds: Double,
) {
    val durationSeconds: Double get() = endSeconds - startSeconds
    val midpointSeconds: Double get() = (startSeconds + endSeconds) * 0.5
}

/**
 * Per-frame instrument activity of one song: the four rows of the MusicUnderstanding
 * InstrumentActivity model (vocals, drums, bass, others), one value per 0.05 s mel frame at
 * 24 kHz, built from the [1, frames, 128, 1] dB mel spectrogram of [AutoMixMelFrontend].
 *
 * The values are the model's raw activations, not calibrated probabilities. On the reference
 * previews (Uptown Funk, Let It Be) vocals averaged 0.43-0.45 with peaks around 0.6 while drums
 * averaged ~0.8, which is why the default vocal threshold below sits at 0.45.
 */
class AutoMixInstrumentActivity(
    val vocals: FloatArray,
    val drums: FloatArray,
    val bass: FloatArray,
    val others: FloatArray,
    val frameSeconds: Double = AutoMixMelFrontend.FRAME_SECONDS,
) {
    val frameCount: Int get() = vocals.size
    val durationSeconds: Double get() = frameCount * frameSeconds

    fun vocalAt(seconds: Double): Float = valueAt(vocals, seconds)
    fun drumAt(seconds: Double): Float = valueAt(drums, seconds)
    fun bassAt(seconds: Double): Float = valueAt(bass, seconds)
    fun otherAt(seconds: Double): Float = valueAt(others, seconds)

    /** The loudest instrument row at [seconds] (ties resolve in vocals, drums, bass, others order). */
    fun dominantAt(seconds: Double): AutoMixInstrument {
        val values = floatArrayOf(vocalAt(seconds), drumAt(seconds), bassAt(seconds), otherAt(seconds))
        var best = 0
        for (index in 1 until values.size) {
            if (values[index] > values[best]) best = index
        }
        return AutoMixInstrument.values()[best]
    }

    /** Smoothed thresholded vocal flags (see [AutoMixInstrumentActivityPost.significantVocals]). */
    fun significantVocals(
        threshold: Float = AutoMixInstrumentActivityPost.DEFAULT_VOCAL_THRESHOLD,
        smoothingSeconds: Double = AutoMixInstrumentActivityPost.DEFAULT_SMOOTHING_SECONDS,
    ): BooleanArray = AutoMixInstrumentActivityPost.significantVocals(
        vocals, frameSeconds, threshold, smoothingSeconds,
    )

    /** Merged significant-vocal intervals, dropping runs shorter than [minSeconds]. */
    fun vocalIntervals(
        threshold: Float = AutoMixInstrumentActivityPost.DEFAULT_VOCAL_THRESHOLD,
        smoothingSeconds: Double = AutoMixInstrumentActivityPost.DEFAULT_SMOOTHING_SECONDS,
        mergeGapSeconds: Double = AutoMixInstrumentActivityPost.DEFAULT_MERGE_GAP_SECONDS,
        minSeconds: Double = AutoMixInstrumentActivityPost.DEFAULT_MIN_VOCAL_SECONDS,
    ): List<AutoMixVocalInterval> = AutoMixInstrumentActivityPost.vocalIntervals(
        significantVocals(threshold, smoothingSeconds),
        frameSeconds,
        mergeGapSeconds,
        minSeconds,
    )

    /** Fraction of frames whose time falls inside [startSeconds, endSeconds) that are significant vocals. */
    fun vocalCoverage(
        startSeconds: Double,
        endSeconds: Double,
        threshold: Float = AutoMixInstrumentActivityPost.DEFAULT_VOCAL_THRESHOLD,
        smoothingSeconds: Double = AutoMixInstrumentActivityPost.DEFAULT_SMOOTHING_SECONDS,
    ): Double = AutoMixInstrumentActivityPost.vocalCoverage(
        significantVocals(threshold, smoothingSeconds),
        frameSeconds,
        startSeconds,
        endSeconds,
    )

    /**
     * True when the [windowSeconds] window ending at [endSeconds] is covered by significant vocals
     * at least [coverage] of the time - the shape the AutoMix planner's leading-vocal flag needs.
     */
    fun hasLeadingVocals(
        endSeconds: Double,
        windowSeconds: Double = DEFAULT_LEADING_VOCAL_WINDOW_SECONDS,
        coverage: Double = 0.5,
        threshold: Float = AutoMixInstrumentActivityPost.DEFAULT_VOCAL_THRESHOLD,
        smoothingSeconds: Double = AutoMixInstrumentActivityPost.DEFAULT_SMOOTHING_SECONDS,
    ): Boolean = AutoMixInstrumentActivityPost.hasSignificantVocals(
        significantVocals(threshold, smoothingSeconds),
        frameSeconds,
        (endSeconds - windowSeconds).coerceAtLeast(0.0),
        endSeconds,
        coverage,
    )

    private fun valueAt(values: FloatArray, seconds: Double): Float {
        if (values.isEmpty()) return 0f
        val index = floor(seconds / frameSeconds).toInt().coerceIn(0, values.size - 1)
        return values[index]
    }

    companion object {
        const val DEFAULT_LEADING_VOCAL_WINDOW_SECONDS: Double = 5.0

        /**
         * Builds the activity from the four model output rows, trimming them to [frames].
         * Kept here (rather than inside the ONNX Runtime analyzer) so the row mapping is testable
         * without an Android runtime.
         */
        fun fromRows(
            vocals: FloatArray,
            drums: FloatArray,
            bass: FloatArray,
            others: FloatArray,
            frames: Int,
        ): AutoMixInstrumentActivity {
            val count = minOf(frames, vocals.size, drums.size, bass.size, others.size).coerceAtLeast(0)
            return AutoMixInstrumentActivity(
                vocals = trim(vocals, count),
                drums = trim(drums, count),
                bass = trim(bass, count),
                others = trim(others, count),
            )
        }

        private fun trim(row: FloatArray, count: Int): FloatArray =
            if (row.size == count) row else row.copyOf(count)
    }
}

/**
 * Pure post-processing for the InstrumentActivity model (no Android dependencies).
 *
 * The model gives one activation per 0.05 s frame; AutoMix needs a yes/no "significant vocals"
 * signal and vocal intervals:
 *  - [significantVocals]: centred moving average over [smoothingSeconds] (default 0.5 s, i.e. 10
 *    frames) followed by a threshold (default 0.45, see [AutoMixInstrumentActivity]); smoothing
 *    suppresses one- or two-frame spikes;
 *  - [vocalIntervals]: runs of significant frames, merged when separated by at most
 *    [DEFAULT_MERGE_GAP_SECONDS] (0.3 s) and dropped when shorter than
 *    [DEFAULT_MIN_VOCAL_SECONDS] (0.25 s);
 *  - [vocalCoverage] / [hasSignificantVocals]: the fraction of a time window that is significant
 *    vocals, used for the leading-vocal decision.
 *
 * The thresholds are ours: the model metadata only names the four target kinds and gives no
 * post-processing configuration (unlike StructuralFeatures' peakPicking), so the numbers come from
 * the preview measurements in the model-conversion notes.
 */
object AutoMixInstrumentActivityPost {
    const val DEFAULT_VOCAL_THRESHOLD: Float = 0.45f
    const val DEFAULT_SMOOTHING_SECONDS: Double = 0.5
    const val DEFAULT_MIN_VOCAL_SECONDS: Double = 0.25
    const val DEFAULT_MERGE_GAP_SECONDS: Double = 0.3

    /**
     * Centred moving average of [vocals] over [smoothingSeconds] (at least one frame), then
     * mean >= threshold. A smoothing span of 0 averages exactly one frame (raw threshold).
     * Windows are clipped at the row edges; the average divides by the frames actually present.
     */
    fun significantVocals(
        vocals: FloatArray,
        frameSeconds: Double = AutoMixMelFrontend.FRAME_SECONDS,
        threshold: Float = DEFAULT_VOCAL_THRESHOLD,
        smoothingSeconds: Double = DEFAULT_SMOOTHING_SECONDS,
    ): BooleanArray {
        require(frameSeconds > 0.0) { "frameSeconds must be positive: " + frameSeconds }
        val flags = BooleanArray(vocals.size)
        if (vocals.isEmpty()) return flags
        val window = (smoothingSeconds / frameSeconds).roundToInt().coerceAtLeast(1)
        val half = window / 2
        val prefix = DoubleArray(vocals.size + 1)
        for (index in vocals.indices) prefix[index + 1] = prefix[index] + vocals[index].toDouble()
        for (index in vocals.indices) {
            val start = (index - half).coerceAtLeast(0)
            val end = (start + window).coerceAtMost(vocals.size)
            val count = end - start
            val mean = (prefix[end] - prefix[start]) / count
            flags[index] = mean >= threshold.toDouble()
        }
        return flags
    }

    /**
     * Turns significant-frame flags into [AutoMixVocalInterval]s: consecutive runs are merged when
     * the gap to the previous run is at most [mergeGapSeconds], and runs shorter than
     * [minSeconds] are dropped afterwards.
     */
    fun vocalIntervals(
        flags: BooleanArray,
        frameSeconds: Double = AutoMixMelFrontend.FRAME_SECONDS,
        mergeGapSeconds: Double = DEFAULT_MERGE_GAP_SECONDS,
        minSeconds: Double = DEFAULT_MIN_VOCAL_SECONDS,
    ): List<AutoMixVocalInterval> {
        require(frameSeconds > 0.0) { "frameSeconds must be positive: " + frameSeconds }
        if (flags.isEmpty()) return emptyList()
        val runs = ArrayList<AutoMixVocalInterval>()
        var index = 0
        while (index < flags.size) {
            if (!flags[index]) {
                index += 1
                continue
            }
            val start = index
            while (index < flags.size && flags[index]) index += 1
            runs.add(AutoMixVocalInterval(start * frameSeconds, index * frameSeconds))
        }
        val merged = ArrayList<AutoMixVocalInterval>(runs.size)
        for (run in runs) {
            val last = merged.lastOrNull()
            if (last != null && run.startSeconds - last.endSeconds <= mergeGapSeconds + 1e-9) {
                merged[merged.size - 1] = AutoMixVocalInterval(last.startSeconds, run.endSeconds)
            } else {
                merged.add(run)
            }
        }
        return merged.filter { it.durationSeconds >= minSeconds - 1e-9 }
    }

    /**
     * Fraction of the frames whose time lies inside [startSeconds, endSeconds) that are significant
     * vocals; 0.0 when the window contains no frames.
     */
    fun vocalCoverage(
        flags: BooleanArray,
        frameSeconds: Double,
        startSeconds: Double,
        endSeconds: Double,
    ): Double {
        require(frameSeconds > 0.0) { "frameSeconds must be positive: " + frameSeconds }
        if (endSeconds <= startSeconds || flags.isEmpty()) return 0.0
        val first = ceil(startSeconds / frameSeconds - 1e-9).toInt().coerceAtLeast(0)
        val endExclusive = ceil(endSeconds / frameSeconds - 1e-9).toInt().coerceAtMost(flags.size)
        val count = endExclusive - first
        if (count <= 0) return 0.0
        var active = 0
        for (index in first until endExclusive) if (flags[index]) active += 1
        return active.toDouble() / count
    }

    /** True when [vocalCoverage] over [startSeconds, endSeconds) reaches [coverage]. */
    fun hasSignificantVocals(
        flags: BooleanArray,
        frameSeconds: Double,
        startSeconds: Double,
        endSeconds: Double,
        coverage: Double = 0.5,
    ): Boolean = vocalCoverage(flags, frameSeconds, startSeconds, endSeconds) >= coverage
}

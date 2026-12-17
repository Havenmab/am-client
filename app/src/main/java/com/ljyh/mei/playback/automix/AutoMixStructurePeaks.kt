package com.ljyh.mei.playback.automix

import kotlin.math.abs

/**
 * The structural model's post-processing: peak picking on the per-frame boundary probabilities.
 *
 * The thresholds and minimum distances come from the model metadata
 * (postprocessingConfiguration.peakPicking): phrases 0.33 / 1.0 s / 1 bar, segments 0.33 / 2.0 s /
 * 2 bars, sections 0.33 / 4.0 s / 3 bars, plus a 1.0 s tolerance at both song ends.
 */
internal object AutoMixStructurePeaks {
    fun pick(
        probabilities: FloatArray,
        frameSeconds: Double,
        threshold: Double,
        minimumDistanceSeconds: Double,
        startToleranceSeconds: Double = 1.0,
        endToleranceSeconds: Double = 1.0,
    ): List<Double> {
        if (probabilities.size < 3) return emptyList()
        val duration = probabilities.size * frameSeconds
        val candidates = ArrayList<Int>()
        for (index in 1 until probabilities.size - 1) {
            val value = probabilities[index]
            if (value < threshold) continue
            if (value >= probabilities[index - 1] && value >= probabilities[index + 1]) candidates.add(index)
        }
        if (candidates.isEmpty()) return emptyList()
        val kept = ArrayList<Int>()
        for (index in candidates.sortedByDescending { probabilities[it] }) {
            val time = index * frameSeconds
            if (time < startToleranceSeconds || time > duration - endToleranceSeconds) continue
            val tooClose = kept.any { abs(it * frameSeconds - time) < minimumDistanceSeconds }
            if (!tooClose) kept.add(index)
        }
        return kept.sortedBy { it * frameSeconds }.map { it * frameSeconds }
    }
}

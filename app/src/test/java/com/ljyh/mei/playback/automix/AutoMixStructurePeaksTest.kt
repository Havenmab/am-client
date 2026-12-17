package com.ljyh.mei.playback.automix

import org.junit.Assert.assertEquals
import org.junit.Test

/** Post-processing of the StructuralFeatures boundary probabilities (see AutoMixStructurePeaks). */
class AutoMixStructurePeaksTest {
    private fun probabilities(vararg points: Pair<Int, Float>): FloatArray {
        val size = points.maxOf { it.first } + 10
        return FloatArray(size) { 0.05f }.also { array ->
            points.forEach { (index, value) -> array[index] = value }
        }
    }

    @Test
    fun picksLocalMaximaAboveTheThresholdAndKeepsTheMinimumDistance() {
        // frames are 0.05 s apart: peaks at 1.5 s (0.5), 2.0 s (0.42), 3.5 s (0.6), 5.0 s (0.2)
        val probabilities = probabilities(30 to 0.5f, 40 to 0.42f, 70 to 0.6f, 100 to 0.2f)

        val peaks = AutoMixStructurePeaks.pick(
            probabilities = probabilities,
            frameSeconds = 0.05,
            threshold = 0.33,
            minimumDistanceSeconds = 1.0,
        )

        // 1.5 s and 2.0 s are too close: the stronger one (1.5 s) wins; 3.5 s is kept; 5.0 s is below
        assertEquals(listOf(1.5, 3.5), peaks)
    }

    @Test
    fun dropsPeaksAtTheSongEdges() {
        // the first peak sits at 0.25 s (inside the 1 s start tolerance), the last at 49.25 s
        // (inside the 1 s end tolerance); the 2.5 s start and 25 s boundary stay
        val probabilities = FloatArray(1000) { 0.05f }
        probabilities[5] = 0.9f
        probabilities[50] = 0.85f
        probabilities[500] = 0.8f
        probabilities[985] = 0.9f

        val peaks = AutoMixStructurePeaks.pick(probabilities, 0.05, 0.33, 1.0)

        assertEquals(listOf(2.5, 25.0), peaks)
    }
}

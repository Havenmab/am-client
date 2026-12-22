package com.ljyh.mei.ui.component.player.overlay

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOutputPanelTest {
    @Test
    fun featherTracksPhoneAndTabletPanelEdgesThroughoutMotion() {
        // A 300px panel with 72px of blur on each side, halfway through the animation.
        fun edges(pivot: Float, progress: Float) =
            outputBlurStops(444f, 72f, pivot, progress).map { it * 444 }.toFloatArray()
        assertArrayEquals(floatArrayOf(73.5f, 145.5f, 298.5f, 370.5f), edges(.5f, .5f), .001f)
        assertArrayEquals(floatArrayOf(10.29f, 82.29f, 235.29f, 307.29f), edges(.07f, .5f), .001f)
        assertArrayEquals(floatArrayOf(147f, 219f, 372f, 444f), edges(1f, .5f), .001f)
        assertArrayEquals(floatArrayOf(0f, 72f, 372f, 444f), edges(.5f, 1f), .001f)
    }

    @Test
    fun closingContractsTheBlurToTheAnchor() {
        for (pivot in listOf(.07f, .5f, 1f)) {
            val stops = outputBlurStops(444f, 72f, pivot, 0f)
            val left = 72f + 294f * pivot
            assertArrayEquals(floatArrayOf(left, left + 6f), floatArrayOf(stops[1] * 444, stops[2] * 444), .001f)
        }
    }

    @Test
    fun springOvershootKeepsMaskStopsInBounds() {
        for (pivot in listOf(.07f, .5f, 1f)) {
            val stops = outputBlurStops(494f, 72f, pivot, 1.02f)
            assertTrue(stops.all { it in 0f..1f })
            assertTrue(stops.asList().zipWithNext().all { (a, b) -> a <= b })
        }
    }
}

package com.ljyh.mei.playback

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tempo-ride rate profile: the style's ts_rate window means the rate reaches its end value before
 * the transition ends (Pop - Delay out settles by 50%). The content-duration integral and its
 * inverse must follow the same window, or the progress clock would disagree with the playback rate.
 */
class AutoMixRateRampTest {
    @Test
    fun rateHoldsAtTheEndValueAfterTheRampWindow() {
        assertEquals(2f, autoMixTempoPlaybackRate(0.5f, 1f, 2f, 0f, 0.5f), 1e-4f)
        assertEquals(2f, autoMixTempoPlaybackRate(0.75f, 1f, 2f, 0f, 0.5f), 1e-4f)
        // a full window keeps the old shape
        assertEquals(1.5f, autoMixTempoPlaybackRate(0.5f, 1f, 2f), 1e-4f)
        assertEquals(1f, autoMixTempoPlaybackRate(0.25f, 1f, 2f, 0.5f, 1f), 1e-4f)
    }

    @Test
    fun contentIntegralFollowsTheWindow() {
        // 8 s at 1x -> 2x, settling at the halfway point: 8s * (1 + 0.75) = 14 s of content
        assertEquals(14_000.0, autoMixTempoContentDuration(8_000L, 1f, 2f, 1f, 0f, 0.5f), 0.01)
        // settling at a quarter: 8s * (1 + 0.875) = 15 s of content
        assertEquals(15_000.0, autoMixTempoContentDuration(8_000L, 1f, 2f, 1f, 0f, 0.25f), 0.01)
        // the full window still gives 8s * (1 + 0.5)
        assertEquals(12_000.0, autoMixTempoContentDuration(8_000L, 1f, 2f), 0.01)
    }

    @Test
    fun progressInversionMatchesTheWindowedIntegral() {
        // window 0..0.5: content at half is 6 s; 7 s lands at 0.5 + 1s / (2x * 8s) = 0.5625
        assertEquals(0.5f, autoMixTempoProgress(6_000L, 8_000L, 1f, 2f, 0f, 0.5f), 1e-3f)
        assertEquals(0.5625f, autoMixTempoProgress(7_000L, 8_000L, 1f, 2f, 0f, 0.5f), 1e-3f)
    }

    @Test
    fun rampWindowIsClampedAndOrdered() {
        assertEquals(0.2f to 0.8f, autoMixRateWindow(0.2f, 0.8f))
        assertEquals(0.6f to 0.6f, autoMixRateWindow(0.6f, 0.4f))
        assertEquals(0f to 1f, autoMixRateWindow(-1f, 2f))
    }
}

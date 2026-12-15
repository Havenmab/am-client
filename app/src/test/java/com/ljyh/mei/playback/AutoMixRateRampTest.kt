package com.ljyh.mei.playback

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tempo-ride rate profile: the style's ts_rate window means the rate reaches its end value before
 * the transition ends (Pop - Delay out settles by 50%). The content-duration integral and its
 * inverse must follow the same window, or the progress clock would disagree with the playback rate.
 *
 * The rate curve is linear: every style's ts_rate automation uses the JSON linear interpolation,
 * which is Apple automation curve tag 128 (apple-automation-ramp.md).
 */
class AutoMixRateRampTest {
    @Test
    fun rateHoldsAtTheEndValueAfterTheRampWindow() {
        assertEquals(2f, autoMixTempoPlaybackRate(0.5f, 1f, 2f, 0f, 0.5f), 1e-4f)
        assertEquals(2f, autoMixTempoPlaybackRate(0.75f, 1f, 2f, 0f, 0.5f), 1e-4f)
        // a full window keeps the old shape
        assertEquals(1.5f, autoMixTempoPlaybackRate(0.5f, 1f, 2f), 1e-4f)
        assertEquals(1f, autoMixTempoPlaybackRate(0.25f, 1f, 2f, 0.5f, 1f), 1e-4f)
        // linear curve (tag 128): quarter points sit on the straight line
        assertEquals(1.25f, autoMixTempoPlaybackRate(0.25f, 1f, 2f), 1e-4f)
        assertEquals(1.75f, autoMixTempoPlaybackRate(0.75f, 1f, 2f), 1e-4f)
        // midpoint of the ramp window is the average of the two rates
        assertEquals(1.5f, autoMixTempoPlaybackRate(0.25f, 1f, 2f, 0f, 0.5f), 1e-4f)
    }

    @Test
    fun contentIntegralFollowsTheWindow() {
        // 8 s at 1x -> 2x, settling at the halfway point: 8s * (1 + 0.75) = 14 s of content
        assertEquals(14_000.0, autoMixTempoContentDuration(8_000L, 1f, 2f, 1f, 0f, 0.5f), 0.01)
        // settling at a quarter: 8s * (1 + 0.875) = 15 s of content
        assertEquals(15_000.0, autoMixTempoContentDuration(8_000L, 1f, 2f, 1f, 0f, 0.25f), 0.01)
        // the full window still gives 8s * (1 + 0.5)
        assertEquals(12_000.0, autoMixTempoContentDuration(8_000L, 1f, 2f), 0.01)
        // linear mid-window: window 0..0.5, u = 0.5 -> integral = span*u^2/2 = 0.0625, so
        // 8s * (1*0.25 + 0.0625) = 2.5 s (a smoothstep curve would only give 2.375 s)
        assertEquals(2_500.0, autoMixTempoContentDuration(8_000L, 1f, 2f, 0.25f, 0f, 0.5f), 0.01)
    }

    @Test
    fun progressInversionMatchesTheWindowedIntegral() {
        // window 0..0.5: content at half is 6 s; 7 s lands at 0.5 + 1s / (2x * 8s) = 0.5625
        assertEquals(0.5f, autoMixTempoProgress(6_000L, 8_000L, 1f, 2f, 0f, 0.5f), 1e-3f)
        assertEquals(0.5625f, autoMixTempoProgress(7_000L, 8_000L, 1f, 2f, 0f, 0.5f), 1e-3f)
        // linear mid-window: content = 8s * (p + p^2) for p <= 0.5
        assertEquals(0.25f, autoMixTempoProgress(2_500L, 8_000L, 1f, 2f, 0f, 0.5f), 1e-3f)
        // 4 s: p + p^2 = 0.5 -> p = (sqrt(3) - 1) / 2 = 0.3660254
        assertEquals(0.3660254f, autoMixTempoProgress(4_000L, 8_000L, 1f, 2f, 0f, 0.5f), 1e-3f)
    }

    @Test
    fun rampWindowIsClampedAndOrdered() {
        assertEquals(0.2f to 0.8f, autoMixRateWindow(0.2f, 0.8f))
        assertEquals(0.6f to 0.6f, autoMixRateWindow(0.6f, 0.4f))
        assertEquals(0f to 1f, autoMixRateWindow(-1f, 2f))
    }

    @Test
    fun nativeRateStepTableIsSampledByContentPositionWithLinearFallback() {
        val lane = AutoMixRateLane(
            songStartSec = 10.0,
            songEndSec = 14.0,
            startRate = 1.0,
            endRate = 2.0,
            steps = listOf(
                AutoMixRateStep(10.0, 11.0, 1.06f),
                AutoMixRateStep(11.0, 13.0, 1.5f),
                AutoMixRateStep(13.0, 14.0, 1.8f),
            ),
        )
        // the step whose song range covers the deck content position wins
        assertEquals(1.06f, autoMixTempoRate(lane, 10.4, 0.9f), 1e-6f)
        assertEquals(1.5f, autoMixTempoRate(lane, 12.0, 0.9f), 1e-6f)
        // the step end is exclusive: the next step owns that position
        assertEquals(1.5f, autoMixTempoRate(lane, 11.0, 0.9f), 1e-6f)
        assertEquals(1.8f, autoMixTempoRate(lane, 13.5, 0.9f), 1e-6f)
        // outside the table / no lane / empty table / NaN position keep the progress ramp
        assertEquals(0.9f, autoMixTempoRate(lane, 9.0, 0.9f), 1e-6f)
        assertEquals(0.9f, autoMixTempoRate(lane, 14.0, 0.9f), 1e-6f)
        assertEquals(0.9f, autoMixTempoRate(null, 11.0, 0.9f), 1e-6f)
        assertEquals(0.9f, autoMixTempoRate(lane.copy(steps = emptyList()), 11.0, 0.9f), 1e-6f)
        assertEquals(0.9f, autoMixTempoRate(lane, Double.NaN, 0.9f), 1e-6f)
        // the continuous ramp law (RateRamp.rateAt) holds at/around the window
        assertEquals(1.0f, lane.rateAt(10.0), 1e-6f)
        assertEquals(1.5f, lane.rateAt(12.0), 1e-6f)
        assertEquals(2.0f, lane.rateAt(14.0), 1e-6f)
        assertEquals(1.0f, lane.rateAt(9.0), 1e-6f)
        assertEquals(2.0f, lane.rateAt(15.0), 1e-6f)
    }
}

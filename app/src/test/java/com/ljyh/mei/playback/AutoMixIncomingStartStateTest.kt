package com.ljyh.mei.playback

import dev.amautomix.automix.scheduler.AutomationPoint
import dev.amautomix.automix.scheduler.LaneTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * The incoming lane's progress-0 DSP state the standby deck must be prepared with. The DSP chain
 * runs on write into the sink, so the standby's paused pre-buffer is rendered with whatever state
 * is set at prepare time. Without the style's opening filter (style 8: high-pass 20 kHz / low-pass
 * 1.2 kHz) the next song bursts at full level for the first ~0.5 s of the transition before the
 * transition loop's filtered audio reaches the output (device log 2026-12-15).
 */
class AutoMixIncomingStartStateTest {
    private fun plan(
        styleId: Int = 8,
        filters: AutoMixStyleFilters? = null,
        effects: AutoMixStyleEffects? = null,
        durationMs: Long = 14_978,
    ): SmartAutoMixPlan = SmartAutoMixPlan(
        outgoingStartMs = 171_103,
        incomingStartMs = 26_503,
        durationMs = durationMs,
        outgoingEndRate = 1f,
        incomingStartRate = 1f,
        confidence = 1.0,
        styleId = styleId,
        styleFilters = filters,
        styleEffects = effects,
    )

    private fun style8Filters(): AutoMixStyleFilters = AutoMixStyleFilters(
        durationSeconds = 14.978,
        outgoing = AutoMixLaneFilter(
            lowPassHz = LaneTrack(
                "LOW_PASS",
                "lp_cutoff_freq",
                listOf(AutomationPoint(0.0, 20_000.0), AutomationPoint(14.978, 200.0)),
            ),
        ),
        incoming = AutoMixLaneFilter(
            highPassHz = LaneTrack(
                "HI_PASS",
                "hp_cutoff_freq",
                listOf(AutomationPoint(0.0, 20_000.0), AutomationPoint(14.978, 10.0)),
            ),
            lowPassHz = LaneTrack(
                "LOW_PASS",
                "lp_cutoff_freq",
                listOf(AutomationPoint(0.0, 1_200.0), AutomationPoint(14.978, 20_000.0)),
            ),
        ),
    )

    @Test
    fun style8IncomingStartsWithItsOpeningFilter() {
        val filters = style8Filters()

        val (state, _) = autoMixIncomingStartState(plan(filters = filters))

        // The incoming lane's opening values, not the bypassed DSPGraph defaults (22 kHz / 10 Hz).
        assertEquals(1_200f, state.lowPassHz, 1f)
        assertEquals(20_000f, state.highPassHz, 1f)
        assertEquals(AutoMixFilterState.DEFAULT_HIGH_PASS_HZ, AutoMixFilterSettings().highPassHz, 0.01f)
    }

    @Test
    fun planWithoutStyleStateKeepsTheBypassedDefaults() {
        val (filters, effects) = autoMixIncomingStartState(null)

        assertEquals(AutoMixFilterState.DEFAULT_LOW_PASS_HZ, filters.lowPassHz, 0.01f)
        assertEquals(AutoMixFilterState.DEFAULT_HIGH_PASS_HZ, filters.highPassHz, 0.01f)
        assertEquals(1f, effects.inputGain, 0f)
    }

    @Test
    fun incomingEffectStateComesFromTheStyleAtProgressZero() {
        val incoming = AutoMixLaneEffect(
            playerGain = LaneTrack(
                "INPUT_GAIN",
                "player_gain",
                listOf(AutomationPoint(0.0, 0.5), AutomationPoint(14.978, 1.0)),
            ),
        )
        val effects = AutoMixStyleEffects(14.978, AutoMixLaneEffect(), incoming)

        val (_, state) = autoMixIncomingStartState(plan(effects = effects))

        assertEquals(0.5f, state.inputGain, 1e-4f)
    }

    @Test
    fun signatureChangesOnlyWithTheStyleState() {
        val filters = style8Filters()
        val base = plan(filters = filters)
        val longer = plan(filters = filters, durationMs = 30_000)
        val otherStyle = plan(styleId = 12, filters = filters)

        assertEquals(autoMixIncomingStartStateKey(base), autoMixIncomingStartStateKey(plan(filters = filters)))
        assertNotEquals(autoMixIncomingStartStateKey(base), autoMixIncomingStartStateKey(longer))
        assertNotEquals(autoMixIncomingStartStateKey(base), autoMixIncomingStartStateKey(otherStyle))
        assertEquals("none", autoMixIncomingStartStateKey(null))
    }
}

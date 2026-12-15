package com.ljyh.mei.playback

import dev.amautomix.automix.scheduler.AutomationPoint
import dev.amautomix.automix.scheduler.LaneTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The AutoMix send/delay chain: the pure DSP (dry passthrough, an echo after the delay time, the
 * feedback tail) and the per-progress sampling of a lane's AUX_DELAY tracks.
 */
class AutoMixEffectTest {
    private val sampleRate = 48_000

    @Test
    fun dryOnlyIsTransparentWhileWetIsMuted() {
        val dsp = AutoMixEffectDsp()
        dsp.configure(sampleRate, 1)
        dsp.apply(AutoMixEffectSettings(wetGain = 0f))

        for (index in 0 until 64) {
            val input = (index + 1) / 64f
            assertEquals(input, dsp.process(input, 0), 1e-6f)
        }
    }

    @Test
    fun wetPathEchoesAfterTheDelayTime() {
        val dsp = AutoMixEffectDsp()
        dsp.configure(sampleRate, 1)
        dsp.apply(
            AutoMixEffectSettings(
                dryGain = 0f,
                wetGain = 1f,
                sendGain = 1f,
                delayDryWet = 1f,
                delaySeconds = 0.01f,
                delayFeedback = 0f,
                delayLowPassHz = 20_000f,
            )
        )
        val output = FloatArray(2_000) { index -> dsp.process(if (index == 0) 1f else 0f, 0) }

        // 0.01 s at 48 kHz = 480 samples
        assertEquals(0f, output[0], 1e-6f)
        val firstEcho = output.indices.firstOrNull { kotlin.math.abs(output[it]) > 0.05f } ?: -1
        assertEquals("first echo index, output[480]=" + output[480], 480, firstEcho)
        assertTrue("echo amplitude " + output[firstEcho], output[firstEcho] > 0.5f)
        // the one-pole low-pass leaves a short decay tail on the echo,
        assertTrue(output[483] < 0.01f)
    }

    @Test
    fun feedbackRepeatsTheEcho() {
        val dsp = AutoMixEffectDsp()
        dsp.configure(sampleRate, 1)
        dsp.apply(
            AutoMixEffectSettings(
                dryGain = 0f,
                wetGain = 1f,
                sendGain = 1f,
                delayDryWet = 1f,
                delaySeconds = 0.01f,
                delayFeedback = 0.5f,
                delayLowPassHz = 20_000f,
            )
        )
        val output = FloatArray(2_000) { index -> dsp.process(if (index == 0) 1f else 0f, 0) }

        assertTrue(output[480] > 0.5f)
        assertTrue(output[960] > 0.25f)
        assertTrue(output[960] < output[480])
    }

    @Test
    fun effectAtScalesTheStylePercentages() {
        val dry = LaneTrack("RECEIVE_MIXER", "fx_mixer_dry", listOf(AutomationPoint(0.0, 1.0), AutomationPoint(10.0, 0.0)))
        val wet = LaneTrack("RECEIVE_MIXER", "fx_mixer_wet", listOf(AutomationPoint(0.0, 0.0), AutomationPoint(10.0, 1.0)))
        val send = LaneTrack("SEND_MIXER", "send_mixer_gain", listOf(AutomationPoint(0.0, 0.5), AutomationPoint(10.0, 0.0)))
        val dryWet = LaneTrack("AUX_DELAY", "fx_delay_dry_wet", listOf(AutomationPoint(0.0, 0.0), AutomationPoint(10.0, 100.0)))
        val feedback = LaneTrack("AUX_DELAY", "fx_delay_feedback", listOf(AutomationPoint(0.0, 35.0), AutomationPoint(10.0, 35.0)))
        val delayTime = LaneTrack("AUX_DELAY", "fx_delay_delay_time", listOf(AutomationPoint(0.0, 0.25), AutomationPoint(10.0, 0.25)))
        val lowPass = LaneTrack("AUX_DELAY", "fx_delay_lp_cutoff_frequency", listOf(AutomationPoint(0.0, 3_000.0), AutomationPoint(10.0, 3_000.0)))
        val effects = AutoMixStyleEffects(
            durationSeconds = 10.0,
            outgoing = AutoMixLaneEffect(
                dryGain = dry,
                wetGain = wet,
                sendGain = send,
                delayDryWet = dryWet,
                delayTime = delayTime,
                delayFeedback = feedback,
                delayLowPassHz = lowPass,
            ),
            incoming = AutoMixLaneEffect(),
        )

        val start = autoMixEffectAt(0f, effects, effects.outgoing)!!
        assertEquals(1f, start.dryGain, 1e-4f)
        assertEquals(0f, start.wetGain, 1e-4f)
        assertEquals(0.5f, start.sendGain, 1e-4f)
        assertEquals(0f, start.delayDryWet, 1e-4f)
        assertEquals(0.35f, start.delayFeedback, 1e-4f)
        assertEquals(0.25f, start.delaySeconds, 1e-4f)
        assertEquals(3_000f, start.delayLowPassHz, 1e-2f)

        val end = autoMixEffectAt(1f, effects, effects.outgoing)!!
        assertEquals(0f, end.dryGain, 1e-4f)
        assertEquals(1f, end.wetGain, 1e-4f)
        assertEquals(0f, end.sendGain, 1e-4f)
        assertEquals(1f, end.delayDryWet, 1e-4f)

        assertNull(autoMixEffectAt(0.5f, effects, effects.incoming))
    }
}

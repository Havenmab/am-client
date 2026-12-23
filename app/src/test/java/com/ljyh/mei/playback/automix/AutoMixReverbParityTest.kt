package com.ljyh.mei.playback.automix

import com.ljyh.mei.playback.AutoMixEffectDsp
import com.ljyh.mei.playback.AutoMixEffectSettings
import com.ljyh.mei.playback.AutoMixLaneEffect
import com.ljyh.mei.playback.AutoMixStyleEffects
import dev.amautomix.automix.scheduler.AutomationPoint
import dev.amautomix.automix.scheduler.LaneTrack
import com.ljyh.mei.playback.autoMixEffectAt
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Independent parity verification for the reverb work (task-14).
 *
 * Oracle sources in /tmp/and-mix-eval/stage2:
 *  - apple-schedule/reverb_stereo.c: AUReverb2 ring lengths, decay and render.
 *  - apple-schedule/smart_reverb_return.c + smart_automations table + smoke.c: Smart 33/44
 *    dynamic sample (high 6, low 5, min .9, max .05, wet 100, gain 1, return 1), send 0->.75 over
 *    2 s, 6.5 s tail.
 *  - android/src/TahoeDsp27.java L654/L730-885: AppleReverb2 for AUX_REVERB/REMIX_FX, clampAudio
 *    [-4, 4], randomize boolean with fixed seed 1, setParams(rxRevTime, rxRevTime * 0.7, 100, 0).
 *  - android/src/TahoeDsp27.java L358-368/L528-537: AUX_REVERB wet-only path and clamps.
 *  - android/resources/transition_styles_27.json: catalog values.
 *
 * The expected ring-length tables were produced by compiling the target reverb_stereo.c and
 * calling tahoe_reverb_stereo_layout / the Java-equivalent no-jitter path. The Smart active+tail
 * golden values were produced by compiling the target smart_reverb_return.c and rendering the same
 * float PCM over 17.5..22.5 s plus the tail. The target assembly body of
 * am_apple_style8_filter_process is not present in /tmp/and-mix-eval, so the C harness used the
 * direct-form-I recurrence the Kotlin port implements; the reverb ring lengths, decay and render
 * path are the target C bodies themselves.
 */
class AutoMixReverbParityTest {
    private val rate = 44_100.0

    // Target tahoe_reverb_stereo_layout tables (seed 1, randomize true).
    private val defaultRings44100 =
        intArrayOf(353, 419, 449, 523, 593, 677, 719, 821, 967, 1039, 1213, 1361, 1549, 1709, 1973, 2207)
    private val defaultRings48000 =
        intArrayOf(389, 449, 487, 571, 647, 739, 787, 907, 1049, 1129, 1319, 1471, 1693, 1861, 2129, 2411)
    private val smart33Rings44100 =
        intArrayOf(39703, 31063, 27449, 21317, 17539, 14221, 13093, 10567, 8161, 7253, 5737, 4783, 3853, 3313, 2671, 2207)
    private val smart33Rings48000 =
        intArrayOf(43201, 33809, 29867, 23201, 19121, 15473, 14249, 11503, 8887, 7901, 6247, 5209, 4201, 3607, 2909, 2411)
    private val aux11Rings44100 =
        intArrayOf(2293, 2437, 2521, 2677, 2819, 2953, 3019, 3181, 3389, 3491, 3697, 3863, 4079, 4229, 4463, 4679)
    private val aux11Rings48000 =
        intArrayOf(2503, 2657, 2741, 2909, 3061, 3217, 3299, 3461, 3691, 3797, 4021, 4211, 4441, 4603, 4861, 5099)
    private val aux14Rings44100 =
        intArrayOf(443, 487, 509, 563, 607, 653, 673, 733, 809, 853, 929, 991, 1087, 1151, 1231, 1327)
    private val aux01_10Rings44100 =
        intArrayOf(443, 541, 593, 727, 853, 1009, 1069, 1277, 1559, 1709, 2063, 2381, 2833, 3191, 3793, 4421)
    private val aux02_08Rings44100 =
        intArrayOf(883, 997, 1061, 1193, 1307, 1447, 1511, 1667, 1889, 1993, 2237, 2437, 2699, 2903, 3221, 3529)

    // Target Java AppleReverb2 zero-jitter layout (randomize = false; configured through Kotlin's
    // -ffp-contract=fma-free path; also equal to the C fma path for these inputs).
    private val noJitterDefault44100 =
        intArrayOf(353, 401, 457, 509, 577, 653, 739, 839, 941, 1061, 1201, 1361, 1531, 1733, 1951, 2207)
    private val noJitterDefault48000 =
        intArrayOf(389, 439, 491, 557, 631, 709, 809, 907, 1021, 1153, 1303, 1481, 1667, 1889, 2129, 2411)
    private val noJitterSmart33_44100 =
        intArrayOf(39703, 32749, 27011, 22271, 18367, 15149, 12491, 10301, 8501, 7013, 5779, 4783, 3931, 3251, 2677, 2207)
    private val noJitterAux11_44100 =
        intArrayOf(2293, 2411, 2531, 2647, 2777, 2909, 3049, 3203, 3359, 3517, 3691, 3877, 4057, 4253, 4463, 4679)
    private val noJitterAux11_48000 =
        intArrayOf(2503, 2617, 2749, 2879, 3019, 3167, 3319, 3491, 3659, 3833, 4013, 4211, 4421, 4637, 4861, 5099)

    // Target smart_reverb_return.c dynamic golden for style 33 at 44.1 kHz, region 17.5..22.5 s:
    // full 220500-frame active region + 256 zero frames from effect_end. Selected sample indices.
    private val smartActiveIndices = intArrayOf(
        0, 1, 2, 3, 4, 5, 6, 7, 100, 1000, 4410, 17640, 44100, 60000, 80000, 100000, 150000, 200000,
        220498, 220499,
    )
    private val smartActiveGolden = floatArrayOf(
        0f, 0f,
        0.00245894236f, -0.00255727069f,
        0.00499256467f, -0.00519203162f,
        0.00744375167f, -0.00774070155f,
        0.00996882189f, -0.0103656752f,
        0.0124113988f, -0.012904143f,
        0.0149267837f, -0.0155174397f,
        0.0173598919f, -0.0180441011f,
        0.194011196f, -0.176678479f,
        -0.181637034f, -0.0947500691f,
        0.0650571287f, -0.156542495f,
        0.144077525f, 0.0182338413f,
        0.265779883f, -0.209850207f,
        0.000409692526f, -0.156454012f,
        0.22944741f, 0.0586186014f,
        0.276138067f, 0.0874048397f,
        -0.318932533f, -0.14762488f,
        0.277748108f, 0.196229503f,
        -0.0831003636f, -0.22585617f,
        -0.080584459f, -0.226321638f,
    )
    private val smartTailIndices = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 10, 50, 100, 200, 255)
    private val smartTailGolden = floatArrayOf(
        -0.0146798333f, -0.0264220238f,
        -0.0145981023f, -0.0265901946f,
        -0.0145161161f, -0.0267563853f,
        -0.0144338738f, -0.0269205589f,
        -0.0143513428f, -0.0270827245f,
        -0.0142685072f, -0.0272428319f,
        -0.0141853495f, -0.0274008736f,
        -0.0141018433f, -0.027556831f,
        -0.0138490153f, -0.0280118734f,
        -0.0098711513f, -0.0319816358f,
        -0.00188413484f, -0.0303172339f,
        0.0265408251f, -0.00414919248f,
        0.0421612523f, 0.0171728209f,
    )

    private fun track(
        instruction: String,
        id: String,
        startValue: Double,
        endValue: Double,
    ): LaneTrack = LaneTrack(
        instruction,
        id,
        listOf(AutomationPoint(0.0, startValue), AutomationPoint(10.0, endValue)),
    )

    private fun track(instruction: String, id: String, value: Double): LaneTrack =
        LaneTrack(instruction, id, listOf(AutomationPoint(0.0, value)))

    private fun expectedRings(
        minimum: Float,
        maximum: Float,
        sampleRate: Double = rate,
        randomize: Boolean = true,
    ): IntArray = IntArray(AutoMixReverb2.DELAY_COUNT).also { out ->
        AutoMixReverb2.reverbLengths(out, sampleRate, minimum, maximum, AutoMixReverb2.draws(1), randomize)
    }

    /** Target TahoeDsp27 HP2 10 Hz -> LP2 22 kHz wet-branch filter chain, one channel. */
    private class WetFilterChain(sampleRate: Double) {
        private val coefficients = arrayOf(
            AutoMixStyle8Filter.coefficients(AutoMixFilterKind.HIGHPASS, 10f, 0f, sampleRate),
            AutoMixStyle8Filter.coefficients(AutoMixFilterKind.LOWPASS, 22000f, 0f, sampleRate),
        )
        private val inputHistory = Array(2) { Array(2) { DoubleArray(2) } }
        private val outputHistory = Array(2) { Array(2) { DoubleArray(2) } }
        private val input = FloatArray(1)
        private val output = FloatArray(1)

        fun process(channel: Int, value: Float): Float {
            input[0] = value
            AutoMixStyle8Filter.process(
                1, input, 1, output, 1, coefficients[0],
                inputHistory[0][channel], outputHistory[0][channel],
            )
            AutoMixStyle8Filter.process(
                1, output, 1, input, 1, coefficients[1],
                inputHistory[1][channel], outputHistory[1][channel],
            )
            return input[0]
        }
    }

    @Test
    fun targetDefaultsAndTransitionMappingsMatchTheOracle() {
        val defaults = AutoMixEffectSettings()
        // TahoeDsp27 eval defaults: REMIX_FX RXvw/RXvd/RXvs/RXvt = 1/1/0/1; AUX_REVERB RVdw/RVlf/RVhf/
        // RVmi/RVma/RVrr/RVga = 0/1/.5/.008/.05/1/0.0 (L327-331, L358-367).
        assertEquals(1f, defaults.reverbSeconds, 0f)
        assertEquals(0f, defaults.reverbSend, 0f)
        assertEquals(1f, defaults.reverbDry, 0f)
        assertEquals(1f, defaults.reverbWet, 0f)
        assertFalse(defaults.reverbOn)
        assertEquals(0f, defaults.auxReverbDryWet, 0f)
        assertEquals(1f, defaults.auxReverbSeconds, 0f)
        assertEquals(0.5f, defaults.auxReverbHighDecay, 0f)
        assertEquals(0.008f, defaults.auxReverbMinDelay, 0f)
        assertEquals(0.05f, defaults.auxReverbMaxDelay, 0f)
        assertEquals(1f, defaults.auxReverbRandomize, 0f)
        assertEquals("RVga default is 0 dB, not 1", 0f, defaults.auxReverbGainDb, 0f)
        assertFalse("direct settings keep the wetGain>0 gate", defaults.wetBranchEnabled)

        // TahoeDsp27 hasWetBranch = AUX_DELAY/AUX_REVERB tracks or fx_mixer_wet: any wet-branch track
        // opens the branch even while wetGain is 0. AutoMixTransition maps that to wetBranchEnabled.
        val wetBranch = AutoMixStyleEffects(
            durationSeconds = 10.0,
            outgoing = AutoMixLaneEffect(
                auxReverbRandomize = track("AUX_REVERB", "fx_reverb_randomize_reflections", 1.0),
            ),
            incoming = AutoMixLaneEffect(),
        )
        assertTrue(
            "AUX_REVERB track opens hasWetBranch",
            autoMixEffectAt(0f, wetBranch, wetBranch.outgoing)!!.wetBranchEnabled,
        )

        val aux = AutoMixStyleEffects(
            durationSeconds = 10.0,
            outgoing = AutoMixLaneEffect(
                auxReverbDryWet = track("AUX_REVERB", "fx_reverb_dry_wet", 0.0, 100.0),
                auxReverbSeconds = track("AUX_REVERB", "fx_reverb_low_frequency_decay_time", 0.001, 30.0),
                auxReverbHighDecaySeconds = track("AUX_REVERB", "fx_reverb_high_frequency_decay_time", 0.001, 30.0),
                auxReverbMinDelaySeconds = track("AUX_REVERB", "fx_reverb_min_delay_time", 0.9, 0.9),
                auxReverbMaxDelaySeconds = track("AUX_REVERB", "fx_reverb_max_delay_time", 0.0001, 0.0001),
                auxReverbRandomize = track("AUX_REVERB", "fx_reverb_randomize_reflections", 0.0, 333.0),
                auxReverbGainDb = track("AUX_REVERB", "fx_reverb_gain", -30.0, 30.0),
            ),
            incoming = AutoMixLaneEffect(),
        )
        val auxStart = autoMixEffectAt(0f, aux, aux.outgoing)!!
        val auxEnd = autoMixEffectAt(1f, aux, aux.outgoing)!!
        assertEquals(0f, auxStart.auxReverbDryWet, 0f)
        assertEquals(1f, auxEnd.auxReverbDryWet, 0f)
        // L364/L363: clamp(..., 0.1, 20).
        assertEquals(0.1f, auxStart.auxReverbSeconds, 1e-7f)
        assertEquals(20f, auxEnd.auxReverbSeconds, 1e-6f)
        assertEquals(0.1f, auxStart.auxReverbHighDecay, 1e-7f)
        assertEquals(20f, auxEnd.auxReverbHighDecay, 1e-6f)
        // L359-360: min .0001..1, max clamp(raw, min + .001, 1).
        assertEquals(0.9f, auxStart.auxReverbMinDelay, 0f)
        assertEquals(0.901f, auxStart.auxReverbMaxDelay, 1e-7f)
        assertEquals(0.901f, auxEnd.auxReverbMaxDelay, 1e-7f)
        // L361: raw value preserved for the boolean threshold; 0 is false, 333 is true.
        assertEquals(0f, auxStart.auxReverbRandomize, 0f)
        assertEquals(333f, auxEnd.auxReverbRandomize, 0f)
        // L366: clamp(-24, 24).
        assertEquals(-24f, auxStart.auxReverbGainDb, 1e-6f)
        assertEquals(24f, auxEnd.auxReverbGainDb, 1e-6f)

        // A style that only mentions one AUX track keeps every target eval fallback, gain 0.
        val partial = AutoMixStyleEffects(
            durationSeconds = 10.0,
            outgoing = AutoMixLaneEffect(
                auxReverbDryWet = track("AUX_REVERB", "fx_reverb_dry_wet", 50.0),
            ),
            incoming = AutoMixLaneEffect(),
        )
        val fallback = autoMixEffectAt(0f, partial, partial.outgoing)!!
        assertEquals(0f, fallback.auxReverbGainDb, 0f)
        assertEquals(1f, fallback.auxReverbSeconds, 0f)
        assertEquals(0.5f, fallback.auxReverbHighDecay, 0f)
        assertEquals(0.008f, fallback.auxReverbMinDelay, 0f)
        assertEquals(0.05f, fallback.auxReverbMaxDelay, 0f)
        assertEquals(1f, fallback.auxReverbRandomize, 0f)

        val remix = AutoMixStyleEffects(
            durationSeconds = 10.0,
            outgoing = AutoMixLaneEffect(
                reverbOn = track("REMIX_FX", "remixfx_reverb_on", 0.0, 1.0),
                reverbTime = track("REMIX_FX", "remixfx_reverb_time", 0.01, 100.0),
            ),
            incoming = AutoMixLaneEffect(),
        )
        val remixStart = autoMixEffectAt(0f, remix, remix.outgoing)!!
        val remixEnd = autoMixEffectAt(1f, remix, remix.outgoing)!!
        assertFalse(remixStart.reverbOn)
        assertTrue(remixEnd.reverbOn)
        // L328: rxRevTime clamp 0.2..20 (not the old 1..200).
        assertEquals(0.2f, remixStart.reverbSeconds, 1e-6f)
        assertEquals(20f, remixEnd.reverbSeconds, 1e-5f)
        // L329-331 eval defaults.
        assertEquals(0f, remixEnd.reverbSend, 0f)
        assertEquals(1f, remixEnd.reverbDry, 0f)
        assertEquals(1f, remixEnd.reverbWet, 0f)

        val missingTime = AutoMixStyleEffects(
            durationSeconds = 10.0,
            outgoing = AutoMixLaneEffect(
                reverbOn = track("REMIX_FX", "remixfx_reverb_on", 1.0),
            ),
            incoming = AutoMixLaneEffect(),
        )
        assertEquals(1f, autoMixEffectAt(0f, missingTime, missingTime.outgoing)!!.reverbSeconds, 0f)
    }

    @Test
    fun ringLengthTablesMatchTheTargetLayoutForEveryConfig() {
        // TahoeDsp27 AppleReverb2 constructor: configureDelayLines(0.008, 0.05, true), fixed seed 1.
        assertArrayEquals(defaultRings44100, AutoMixReverb2(rate).ringFrames)
        assertArrayEquals(defaultRings48000, AutoMixReverb2(48_000.0).ringFrames)

        // REMIX_FX and AUX_REVERB default/range layouts.
        assertArrayEquals(defaultRings44100, expectedRings(0.008f, 0.05f, 44_100.0))
        assertArrayEquals(defaultRings48000, expectedRings(0.008f, 0.05f, 48_000.0))
        // AUX styles 11/13: min .052, max .106.
        assertArrayEquals(aux11Rings44100, expectedRings(0.052f, 0.106f, 44_100.0))
        assertArrayEquals(aux11Rings48000, expectedRings(0.052f, 0.106f, 48_000.0))
        // AUX style 14 after its zero-length step: min .01, max .03.
        assertArrayEquals(aux14Rings44100, expectedRings(0.01f, 0.03f, 44_100.0))
        // Smart 33/44 after its zero-length step: min .9, max .05 (min > max is the target).
        assertArrayEquals(smart33Rings44100, expectedRings(0.9f, 0.05f, 44_100.0))
        assertArrayEquals(smart33Rings48000, expectedRings(0.9f, 0.05f, 48_000.0))
        // The AUX dynamic min/max rewrite tables.
        assertArrayEquals(aux01_10Rings44100, expectedRings(0.01f, 0.1f, 44_100.0))
        assertArrayEquals(aux02_08Rings44100, expectedRings(0.02f, 0.08f, 44_100.0))
    }

    @Test
    fun randomizeFlagUsesFixedSeedOneJitterOrZeroJitter() {
        // reverbLengths(..., randomize=false): zero jitter (Java jitter = randomize ? ... : 0).
        assertArrayEquals(
            noJitterDefault44100,
            expectedRings(0.008f, 0.05f, 44_100.0, randomize = false),
        )
        assertArrayEquals(
            noJitterDefault48000,
            expectedRings(0.008f, 0.05f, 48_000.0, randomize = false),
        )
        assertArrayEquals(
            noJitterAux11_44100,
            expectedRings(0.052f, 0.106f, 44_100.0, randomize = false),
        )
        assertArrayEquals(
            noJitterAux11_48000,
            expectedRings(0.052f, 0.106f, 48_000.0, randomize = false),
        )
        assertArrayEquals(
            noJitterSmart33_44100,
            expectedRings(0.9f, 0.05f, 44_100.0, randomize = false),
        )

        val reverb = AutoMixReverb2(rate)
        assertTrue(reverb.delayJitterEnabled)
        assertArrayEquals(defaultRings44100, reverb.ringFrames)

        // configureDelayLines(0.008, 0.05, false) rebuilds and resets; a repeat is a no-op.
        assertTrue(reverb.configureDelayLines(0.008f, 0.05f, randomize = false))
        assertFalse(reverb.delayJitterEnabled)
        assertArrayEquals(noJitterDefault44100, reverb.ringFrames)
        assertFalse(reverb.configureDelayLines(0.008f, 0.05f, randomize = false))

        // Turning randomization back on uses the fixed seed-1 draws, never a raw catalog value.
        assertTrue(reverb.configureDelayLines(0.008f, 0.05f, randomize = true))
        assertTrue(reverb.delayJitterEnabled)
        assertArrayEquals(defaultRings44100, reverb.ringFrames)

        // Smart 33/44 min .9 / max .05 rebuild follows the same randomize flag.
        assertTrue(reverb.configureDelayLines(0.9f, 0.05f, randomize = true))
        assertArrayEquals(smart33Rings44100, reverb.ringFrames)
        assertTrue(reverb.configureDelayLines(0.9f, 0.05f, randomize = false))
        assertArrayEquals(noJitterSmart33_44100, reverb.ringFrames)
    }

    @Test
    fun decayUsesTargetFloatDivisionAndMatchesTheGoldCoefficients() {
        // REMIX_FX target setParams(6, 4.2, 100, 0): high < low, so the float division
        // (low_decay / shorter) at reverb_stereo.c:99 / TahoeDsp27:827 is observable.
        val low = 6f
        val high = 4.2f
        val reverb = AutoMixReverb2(rate, clampRingWrite = true)
        reverb.initialize(
            minimumDelay = 0.008f,
            maximumDelay = 0.05f,
            seed = 1,
            lowDecay = low,
            highDecay = high,
            wetPercent = 100f,
            gainDb = 0f,
            randomize = true,
        )

        val shorter = if (high > low) low else high
        val ratio = (low / shorter).toDouble()
        val damping = 1.0 - ratio * ratio
        val expectedHistory = FloatArray(16)
        val expectedRing = FloatArray(16)
        var total = 0f
        for (index in 0 until 16) {
            val seconds = defaultRings44100[index] / rate
            val exponent = (seconds * -3.0) / low.toDouble()
            val decay = maxOf(10.0.pow(exponent), 0.0001)
            var history = damping * (exponent * 0.575646273248512)
            if (history > 0.99) history = 0.99
            val ring = decay * (1.0 - history)
            expectedHistory[index] = history.toFloat()
            expectedRing[index] = (ring * 0.25).toFloat()
            total += expectedRing[index]
        }
        val expectedWetGain = (1.0f / total) * 1f
        val shorterRatio = (shorter / low).toDouble()
        val projection = ((1.0 - shorterRatio) / (shorterRatio + 1.0)).toFloat()
        val expectedCurrentGain = (1.0 / (1.0 - projection.toDouble())).toFloat()
        val expectedPreviousGain = -(projection * expectedCurrentGain)

        assertArrayEquals(defaultRings44100, reverb.ringFrames)
        assertArrayEquals("history gains (target float ratio)", expectedHistory, reverb.historyGainValues, 0f)
        assertArrayEquals("ring gains", expectedRing, reverb.ringGainValues, 0f)
        assertEquals("normalized wet gain", expectedWetGain, reverb.wetGain, 0f)
        assertEquals(1f, reverb.wetFraction, 0f)
        assertEquals(expectedCurrentGain, reverb.currentGain, 0f)
        assertEquals(expectedPreviousGain, reverb.previousGain, 0f)

        // Demonstrate this test is sensitive to the old double-ratio mistake.
        val doubleRatio = low.toDouble() / shorter.toDouble()
        val doubleDamping = 1.0 - doubleRatio * doubleRatio
        val exponent = (defaultRings44100[0] / rate * -3.0) / low.toDouble()
        var doubleHistory = doubleDamping * (exponent * 0.575646273248512)
        if (doubleHistory > 0.99) doubleHistory = 0.99
        assertTrue(
            "float and double ratios must differ for 6 / 4.2",
            abs(doubleHistory.toFloat() - expectedHistory[0]) > 0f,
        )

        // Smart 33/44 high > low: ratio is exactly 1, so history/damping are zero.
        val smart = AutoMixReverb2(rate)
        smart.initialize(
            minimumDelay = 0.9f,
            maximumDelay = 0.05f,
            seed = 1,
            lowDecay = 5f,
            highDecay = 6f,
            wetPercent = 100f,
            gainDb = 1f,
            randomize = true,
        )
        assertArrayEquals(smart33Rings44100, smart.ringFrames)
        for (index in 0 until 16) {
            assertEquals(0f, smart.historyGainValues[index], 0f)
        }
        assertEquals(1f, smart.currentGain, 0f)
        assertEquals(0f, smart.previousGain, 0f)
    }

    @Test
    fun remixReverbMatchesSetParamsTimeHighDecayWet100Gain0() {
        val settings = AutoMixEffectSettings(
            dryGain = 1f,
            wetGain = 0f,
            reverbOn = true,
            reverbSend = 1f,
            reverbDry = 0f,
            reverbWet = 1f,
            reverbSeconds = 6f,
        )
        val dsp = AutoMixEffectDsp()
        dsp.configure(rate.toInt(), 2)
        dsp.apply(settings)

        assertArrayEquals(
            "REMIX_FX keeps the default .008/.05 seed-1 ring layout",
            defaultRings44100,
            dsp.remixReverbRingFrames!!,
        )
        val reference = AutoMixReverb2(rate, clampRingWrite = true)
        reference.initialize(
            minimumDelay = 0.008f,
            maximumDelay = 0.05f,
            seed = 1,
            lowDecay = 6f,
            highDecay = 6f * 0.7f,
            wetPercent = 100f,
            gainDb = 0f,
            randomize = true,
        )
        val input = FloatArray(2)
        val output = FloatArray(2)
        val referenceOutput = FloatArray(2)
        val scratch = FloatArray(16)
        for (index in 0 until 4_000) {
            val left = if (index == 0) 1f else 0f
            val right = if (index == 0) -0.5f else 0f
            input[0] = left
            input[1] = right
            dsp.processFrame(input, output)
            // Target L487-490 at dry=0, wet=1, send=1: out = reverb.out.
            reference.renderFrame(left, right, referenceOutput, scratch)
            assertEquals("REMIX left frame " + index, referenceOutput[0], output[0], 1e-6f)
            assertEquals("REMIX right frame " + index, referenceOutput[1], output[1], 1e-6f)
        }
    }

    @Test
    fun remixReverbRunsWheneverOnAndAppliesDryEvenAtZeroSendOrWet() {
        val zeroSend = AutoMixEffectSettings(
            dryGain = 1f,
            wetGain = 0f,
            reverbOn = true,
            reverbSend = 0f,
            reverbDry = 0.5f,
            reverbWet = 0.5f,
            reverbSeconds = 2f,
        )
        val dspSend = AutoMixEffectDsp()
        dspSend.configure(rate.toInt(), 2)
        dspSend.apply(zeroSend)
        assertNotNull("setParams runs whenever reverbOn", dspSend.remixReverbRingFrames)
        val input = floatArrayOf(1f, 0f)
        val output = FloatArray(2)
        dspSend.processFrame(input, output)
        // L488-490: input 1 -> l * rxRevDry(0.5) + out(0) * rxRevWet = 0.5; then dryGain 1, wetGain 0.
        assertEquals("REMIX dry at send=0", 0.5f, output[0], 1e-6f)

        val zeroWet = AutoMixEffectSettings(
            dryGain = 1f,
            wetGain = 0f,
            reverbOn = true,
            reverbSend = 1f,
            reverbDry = 0.5f,
            reverbWet = 0f,
            reverbSeconds = 2f,
        )
        val dspWet = AutoMixEffectDsp()
        dspWet.configure(rate.toInt(), 2)
        dspWet.apply(zeroWet)
        assertNotNull("setParams runs whenever reverbOn", dspWet.remixReverbRingFrames)
        val outputWet = FloatArray(2)
        dspWet.processFrame(input, outputWet)
        // First reverb frame has out=0, so l is still scaled by rxRevDry.
        assertEquals("REMIX dry at wet=0", 0.5f, outputWet[0], 1e-6f)
    }

    @Test
    fun auxReverbMatchesWetOnlyAppleReverb2ThenHp2Lp2() {
        val settings = AutoMixEffectSettings(
            dryGain = 0f,
            wetGain = 1f,
            sendGain = 1f,
            delayDryWet = 0f,
            delayFeedback = 0f,
            auxReverbDryWet = 1f,
            auxReverbSeconds = 2f,
            auxReverbHighDecay = 1f,
            auxReverbMinDelay = 0.008f,
            auxReverbMaxDelay = 0.05f,
            auxReverbRandomize = 333f,
            auxReverbGainDb = 0f,
        )
        val dsp = AutoMixEffectDsp()
        dsp.configure(rate.toInt(), 2)
        dsp.apply(settings)
        val sample = dsp.currentAuxSample
        assertNotNull(sample)
        assertTrue("raw RVrr 333 is the boolean true", sample!!.reverb.randomize)
        assertEquals("fixed seed 1, not 333", 1f, sample.reverb.seed, 0f)
        assertEquals(100f, sample.reverb.wetPercent, 0f)
        assertEquals(0f, sample.reverb.gainDb, 0f)
        assertEquals(2f, sample.reverb.lowDecay, 0f)
        assertEquals(1f, sample.reverb.highDecay, 0f)

        val reference = AutoMixReverb2(rate, clampRingWrite = true)
        reference.initialize(
            minimumDelay = 0.008f,
            maximumDelay = 0.05f,
            seed = 1,
            lowDecay = 2f,
            highDecay = 1f,
            wetPercent = 100f,
            gainDb = 0f,
            randomize = true,
        )
        val filter = WetFilterChain(rate)
        val input = FloatArray(2)
        val output = FloatArray(2)
        val referenceOutput = FloatArray(2)
        val scratch = FloatArray(16)
        for (index in 0 until 4_000) {
            val left = if (index == 0) 1f else 0f
            val right = if (index == 0) -0.5f else 0f
            input[0] = left
            input[1] = right
            dsp.processFrame(input, output)
            reference.renderFrame(left, right, referenceOutput, scratch)
            // Target L528-537: AUReverb2 output (already wet-mixed) -> HP2 -> LP2 -> wetGain;
            // dryGain is 0 here. No wet recovery and no extra dry/send term.
            val expectedLeft = filter.process(0, referenceOutput[0]) * settings.wetGain
            val expectedRight = filter.process(1, referenceOutput[1]) * settings.wetGain
            assertEquals("AUX left frame " + index, expectedLeft, output[0], 1e-6f)
            assertEquals("AUX right frame " + index, expectedRight, output[1], 1e-6f)
        }
        assertArrayEquals(defaultRings44100, dsp.auxReverbRingFrames!!)
    }

    @Test
    fun auxRandomizeZeroUsesZeroJitterAndMinMaxChangeRebuildsRings() {
        fun auxSettings(
            randomize: Float,
            minimum: Float = 0.008f,
            maximum: Float = 0.05f,
        ) = AutoMixEffectSettings(
            dryGain = 0f,
            wetGain = 1f,
            sendGain = 1f,
            delayDryWet = 0f,
            delayFeedback = 0f,
            auxReverbDryWet = 0.5f,
            auxReverbSeconds = 2f,
            auxReverbHighDecay = 1f,
            auxReverbMinDelay = minimum,
            auxReverbMaxDelay = maximum,
            auxReverbRandomize = randomize,
            auxReverbGainDb = 0f,
        )
        val input = floatArrayOf(1f, 1f)
        val output = FloatArray(2)

        val off = AutoMixEffectDsp()
        off.configure(rate.toInt(), 2)
        off.apply(auxSettings(randomize = 0f))
        val offSample = off.currentAuxSample
        assertNotNull(offSample)
        assertFalse("raw RVrr 0 is false", offSample!!.reverb.randomize)
        assertEquals(1f, offSample.reverb.seed, 0f)
        off.processFrame(input, output)
        assertArrayEquals("randomize=false zero-jitter layout", noJitterDefault44100, off.auxReverbRingFrames!!)

        val on = AutoMixEffectDsp()
        on.configure(rate.toInt(), 2)
        on.apply(auxSettings(randomize = 333f, minimum = 0.01f, maximum = 0.1f))
        val onSample = on.currentAuxSample
        assertNotNull(onSample)
        assertTrue("raw RVrr 333 is true", onSample!!.reverb.randomize)
        assertEquals(1f, onSample.reverb.seed, 0f)
        on.processFrame(input, output)
        assertArrayEquals("min .01 / max .1 jittered layout", aux01_10Rings44100, on.auxReverbRingFrames!!)

        // Min/max change: configureDelayLines rebuilds the rings and resets reverb history while
        // the HP2/LP2 wet-branch filters are separate and keep their state. Use a fresh DSP so
        // the reference and the production chain both start from zero state.
        val changing = AutoMixEffectDsp()
        changing.configure(rate.toInt(), 2)
        changing.apply(auxSettings(randomize = 333f, minimum = 0.01f, maximum = 0.1f))
        val filter = WetFilterChain(rate)
        val reference = AutoMixReverb2(rate, clampRingWrite = true)
        reference.initialize(
            minimumDelay = 0.01f,
            maximumDelay = 0.1f,
            seed = 1,
            lowDecay = 2f,
            highDecay = 1f,
            wetPercent = 50f,
            gainDb = 0f,
            randomize = true,
        )
        val referenceOutput = FloatArray(2)
        val scratch = FloatArray(16)
        for (index in 0 until 600) {
            val value = if (index == 0) 1f else 0f
            input[0] = value
            input[1] = value
            changing.processFrame(input, output)
            reference.renderFrame(value, value, referenceOutput, scratch)
            assertEquals("pre-change left " + index, filter.process(0, referenceOutput[0]), output[0], 1e-6f)
            assertEquals("pre-change right " + index, filter.process(1, referenceOutput[1]), output[1], 1e-6f)
        }
        changing.apply(auxSettings(randomize = 333f, minimum = 0.02f, maximum = 0.08f))
        val fresh = AutoMixReverb2(rate, clampRingWrite = true)
        fresh.initialize(
            minimumDelay = 0.02f,
            maximumDelay = 0.08f,
            seed = 1,
            lowDecay = 2f,
            highDecay = 1f,
            wetPercent = 50f,
            gainDb = 0f,
            randomize = true,
        )
        for (index in 0 until 1_000) {
            input[0] = 0f
            input[1] = 0f
            changing.processFrame(input, output)
            fresh.renderFrame(0f, 0f, referenceOutput, scratch)
            assertEquals("post-change left " + index, filter.process(0, referenceOutput[0]), output[0], 1e-6f)
            assertEquals("post-change right " + index, filter.process(1, referenceOutput[1]), output[1], 1e-6f)
        }
        assertArrayEquals("min .02 / max .08 jittered layout", aux02_08Rings44100, changing.auxReverbRingFrames!!)
    }

    @Test
    fun wetBranchAppliesHp2Lp2EvenWhenAuxReverbWetIsZero() {
        // TahoeDsp27 L334/L528-537: hasWetBranch is true for AUX_DELAY-only styles too (10/15/16)
        // and for AUX_REVERB at fx_reverb_dry_wet=0. auxReverb at wet=0 is a passthrough, then
        // hp2/lp2 run before wetGain. With dryGain=0, wetGain=1, delayDryWet=0 the output must be
        // exactly the HP2(10 Hz)->LP2(22 kHz) filtered send, not the raw send.
        val settings = AutoMixEffectSettings(
            wetBranchEnabled = true,
            dryGain = 0f,
            wetGain = 1f,
            sendGain = 1f,
            delayDryWet = 0f,
            delayFeedback = 0f,
            auxReverbDryWet = 0f,
            auxReverbSeconds = 2f,
            auxReverbHighDecay = 1f,
            auxReverbMinDelay = 0.008f,
            auxReverbMaxDelay = 0.05f,
            auxReverbRandomize = 1f,
            auxReverbGainDb = 0f,
        )
        val dsp = AutoMixEffectDsp()
        dsp.configure(rate.toInt(), 2)
        dsp.apply(settings)
        val filter = WetFilterChain(rate)
        val input = floatArrayOf(1f, 1f)
        val output = FloatArray(2)
        for (index in 0 until 4_410) {
            dsp.processFrame(input, output)
            assertEquals("wet=0 left frame " + index, filter.process(0, 1f), output[0], 1e-6f)
            assertEquals("wet=0 right frame " + index, filter.process(1, 1f), output[1], 1e-6f)
        }
        // The per-frame comparison above is the exact parity check. After 100 ms the 10 Hz high-pass
        // has attenuated the DC drive strongly but not to zero (and the output must not remain 1.0).
        assertTrue("HP2 must attenuate wet=0 DC, got " + output[0], abs(output[0]) < 0.1f)
    }

    @Test
    fun smart33DynamicSampleRingsTailAndOutputMatchTargetGolden() {
        val engine = KotlinSmartPcm(33, 44_100, 17.5, 22.5, 0.5, 5.5)
        assertEquals(771_750L, engine.startFrame())
        // ceil(22.5 * 44100) + ceil((max decay 6 s + 0.5 s margin) * 44100) = 992250 + 286650.
        assertEquals(1_278_900L, engine.tailEndFrame())
        val sample = engine.currentReverbSample
        // Target zero-length steps at region start, sampled at initial_song_time + 1e-6:
        // high 0.001->6, low 0.001->5, min 0.008->0.9, wet 0->100, return 0->1 (smoke.c 604-634).
        assertEquals(6f, sample.reverb.highDecay, 0f)
        assertEquals(5f, sample.reverb.lowDecay, 0f)
        assertEquals(0.9f, sample.reverb.minimumDelay, 0f)
        assertEquals(0.05f, sample.reverb.maximumDelay, 0f)
        assertEquals(100f, sample.reverb.wetPercent, 0f)
        assertEquals(1f, sample.reverb.gainDb, 0f)
        assertEquals(1f, sample.reverb.seed, 0f)
        assertTrue(sample.reverb.randomize)
        assertEquals(1f, sample.returnGain, 0f)

        val activeFrames = 220_500
        val active = ByteBuffer.allocateDirect(activeFrames * 2 * 4).order(ByteOrder.nativeOrder())
        for (index in 0 until activeFrames) {
            active.putFloat((0.25 * sin(0.01 * index)).toFloat())
            active.putFloat((-0.2 * sin(0.013 * index)).toFloat())
        }
        active.flip()
        assertTrue(engine.process(active, activeFrames, 4, 771_750L))
        assertArrayEquals("Smart 33 min .9 / max .05 ring layout", smart33Rings44100, engine.reverbDelayFrames)
        for (index in smartActiveIndices.indices) {
            val frame = smartActiveIndices[index]
            assertEquals(
                "active left[" + frame + "]",
                smartActiveGolden[2 * index],
                active.getFloat(frame * 8),
                1e-6f,
            )
            assertEquals(
                "active right[" + frame + "]",
                smartActiveGolden[2 * index + 1],
                active.getFloat(frame * 8 + 4),
                1e-6f,
            )
        }

        val tailFrames = 256
        val tail = ByteBuffer.allocateDirect(tailFrames * 2 * 4).order(ByteOrder.nativeOrder())
        for (index in 0 until tailFrames) {
            tail.putFloat(0f)
            tail.putFloat(0f)
        }
        tail.flip()
        assertTrue(engine.process(tail, tailFrames, 4, 992_250L))
        for (index in smartTailIndices.indices) {
            val frame = smartTailIndices[index]
            assertEquals(
                "tail left[" + frame + "]",
                smartTailGolden[2 * index],
                tail.getFloat(frame * 8),
                1e-6f,
            )
            assertEquals(
                "tail right[" + frame + "]",
                smartTailGolden[2 * index + 1],
                tail.getFloat(frame * 8 + 4),
                1e-6f,
            )
        }
        assertEquals(992_250L + tailFrames, engine.processedThroughFrame())
    }

    @Test
    fun smartTailLengthUsesTheCeilOfSixPointFiveSeconds() {
        // Non-integer 6.5 * rate: target tahoe_smart_reverb_tail_frames uses ceil.
        val engine = KotlinSmartPcm(33, 44_101, 0.0, 0.5, 1.0, 2.0)
        val endFrame = kotlin.math.ceil(0.5 * 44_101).toLong()
        val tailFrames = kotlin.math.ceil(6.5 * 44_101).toLong()
        assertEquals(endFrame + tailFrames, engine.tailEndFrame())
    }

    @Test
    fun wetBranchFlagRunsAuxReverbAtZeroWetGain() {
        // Styles 5/7/14/16/17 ramp fx_mixer_wet from 0 while AUX_DELAY/AUX_REVERB is active: target
        // hasWetBranch runs the wet stages regardless of the current gain, so reverb/filter history
        // advances. wetBranchEnabled carries that; direct settings without it keep wetGain>0.
        val base = AutoMixEffectSettings(
            dryGain = 1f,
            wetGain = 0f,
            sendGain = 1f,
            delayDryWet = 0f,
            delayFeedback = 0f,
            auxReverbDryWet = 1f,
            auxReverbSeconds = 2f,
            auxReverbHighDecay = 1f,
            auxReverbMinDelay = 0.008f,
            auxReverbMaxDelay = 0.05f,
            auxReverbRandomize = 1f,
            auxReverbGainDb = 0f,
            wetBranchEnabled = true,
        )
        val dsp = AutoMixEffectDsp()
        dsp.configure(rate.toInt(), 2)
        dsp.apply(base)
        assertNotNull("wetBranchEnabled builds the AUX stage at wetGain 0", dsp.currentAuxSample)
        val input = floatArrayOf(0.5f, -0.25f)
        val output = FloatArray(2)
        dsp.processFrame(input, output)
        // Output is dryGain * input only while fx_mixer_wet is 0; the wet stage still ran.
        assertEquals("wetGain=0 left is dry", 0.5f, output[0], 1e-6f)
        assertEquals("wetGain=0 right is dry", -0.25f, output[1], 1e-6f)
        assertArrayEquals(defaultRings44100, dsp.auxReverbRingFrames!!)

        val off = AutoMixEffectDsp()
        off.configure(rate.toInt(), 2)
        off.apply(base.copy(wetBranchEnabled = false))
        assertNull("without the flag wetGain=0 leaves the aux stage off", off.currentAuxSample)
    }

    @Test
    fun smart44OutgoingMatchesStyle33TargetGolden() {
        // Style 44 has the same six lane-0 outgoing reverb rows as style 33 (and adds the lane-1
        // incoming OUT_GAIN ramp, which is not part of the outgoing SmartPcm). Its outgoing engine
        // must therefore produce the identical target golden.
        val engine = KotlinSmartPcm(44, 44_100, 17.5, 22.5, 0.5, 5.5)
        assertEquals(771_750L, engine.startFrame())
        assertEquals(1_278_900L, engine.tailEndFrame())
        val sample = engine.currentReverbSample
        assertEquals(6f, sample.reverb.highDecay, 0f)
        assertEquals(5f, sample.reverb.lowDecay, 0f)
        assertEquals(0.9f, sample.reverb.minimumDelay, 0f)
        assertEquals(0.05f, sample.reverb.maximumDelay, 0f)
        assertEquals(100f, sample.reverb.wetPercent, 0f)
        assertEquals(1f, sample.reverb.gainDb, 0f)
        assertEquals(1f, sample.returnGain, 0f)

        val activeFrames = 220_500
        val active = ByteBuffer.allocateDirect(activeFrames * 2 * 4).order(ByteOrder.nativeOrder())
        for (index in 0 until activeFrames) {
            active.putFloat((0.25 * sin(0.01 * index)).toFloat())
            active.putFloat((-0.2 * sin(0.013 * index)).toFloat())
        }
        active.flip()
        assertTrue(engine.process(active, activeFrames, 4, 771_750L))
        assertArrayEquals("Smart 44 min .9 / max .05 ring layout", smart33Rings44100, engine.reverbDelayFrames)
        for (index in smartActiveIndices.indices) {
            val frame = smartActiveIndices[index]
            assertEquals(
                "style 44 active left[" + frame + "]",
                smartActiveGolden[2 * index],
                active.getFloat(frame * 8),
                1e-6f,
            )
            assertEquals(
                "style 44 active right[" + frame + "]",
                smartActiveGolden[2 * index + 1],
                active.getFloat(frame * 8 + 4),
                1e-6f,
            )
        }

        val tailFrames = 256
        val tail = ByteBuffer.allocateDirect(tailFrames * 2 * 4).order(ByteOrder.nativeOrder())
        for (index in 0 until tailFrames) {
            tail.putFloat(0f)
            tail.putFloat(0f)
        }
        tail.flip()
        assertTrue(engine.process(tail, tailFrames, 4, 992_250L))
        for (index in smartTailIndices.indices) {
            val frame = smartTailIndices[index]
            assertEquals(
                "style 44 tail left[" + frame + "]",
                smartTailGolden[2 * index],
                tail.getFloat(frame * 8),
                1e-6f,
            )
            assertEquals(
                "style 44 tail right[" + frame + "]",
                smartTailGolden[2 * index + 1],
                tail.getFloat(frame * 8 + 4),
                1e-6f,
            )
        }
    }
}

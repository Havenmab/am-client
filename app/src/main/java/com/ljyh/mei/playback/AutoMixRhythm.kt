package com.ljyh.mei.playback

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** 26B131 LFO bank (0x2ad6566a8), in beats: four multi-bar periods, then whole-note divisions. */
internal val REMIX_LFO_BEATS: DoubleArray = doubleArrayOf(
    64.0, 32.0, 16.0, 8.0, 4.0, 2.0, 4.0 / 3.0, 1.0,
    2.0 / 3.0, 0.5, 1.0 / 3.0, 0.25, 1.0 / 6.0, 0.125, 1.0 / 12.0, 0.0625,
)

/** 26B131 repeater loop lengths in beats, indexed by remixfx_repeater_rate (0..7). */
internal val REMIX_REPEATER_BEATS: DoubleArray = doubleArrayOf(
    8.0, 4.0, 2.0, 1.0, 0.5, 0.25, 0.125, 0.0625,
)

/**
 * AURemixFX gater, ported from And-Mix TahoeDsp27.java:
 *  - rate is an index into REMIX_LFO_BEATS (beat-synced period); phase advances
 *    2*pi / (periodBeats * beatFrames) per sample;
 *  - pulse width (remixfx_gater_pw, default 0.5, not sampled by the bridge) sets
 *    lower = 0.8 - 1.8*pw, upper = 1.0 - 1.8*pw; open = clamp((sin(phase) - lower) /
 *    (upper - lower), 0, 1); gain = 1 - depth * (1 - open);
 *  - the gater noise layer (remixfx_gater_noise_level/cutoff) is not modelled: every
 *    reachable style leaves noise_level at 0, so gateNoiseGain would be 0 anyway.
 */
internal class AutoMixGaterDsp {
    private var phase = 0.0
    private var increment = 0.0
    private var lower = 0.0
    private var upper = 0.2
    private var depth = 1f
    private var active = false
    private var noiseGain = 0f
    private var noiseCutoff = 0.5f
    private var noiseSeed = NOISE_SEED
    private val noiseLp = FloatArray(2)

    fun apply(
        rateIndex: Float,
        depth: Float,
        pulseWidth: Float,
        noiseLevel: Float,
        noiseCutoff: Float,
        beatsPerMinute: Float,
        sampleRate: Int,
        on: Boolean,
    ) {
        val index = rateIndex.roundToInt().coerceIn(0, REMIX_LFO_BEATS.size - 1)
        val bpm = if (beatsPerMinute.isFinite() && beatsPerMinute > 20f && beatsPerMinute < 300f) {
            beatsPerMinute.toDouble()
        } else {
            120.0
        }
        val beatFrames = 60.0 * sampleRate / bpm
        increment = 2.0 * PI / (REMIX_LFO_BEATS[index] * beatFrames)
        val pw = pulseWidth.coerceIn(0f, 1f).toDouble()
        lower = 0.8 - 1.8 * pw
        upper = 1.0 - 1.8 * pw
        this.depth = depth.coerceIn(0f, 1f)
        // TahoeDsp27: n = noiseLevel * noiseCutoff; gateNoiseGain = 10^(3 * (n - 1)) when n > 0.
        val cutoff = noiseCutoff.coerceIn(0f, 1f)
        val n = noiseLevel.coerceIn(0f, 1f) * cutoff
        noiseGain = if (n <= 0f) 0f else 10.0.pow(3.0 * (n - 1.0)).toFloat()
        this.noiseCutoff = cutoff
        // Like the native gate, the noise layer keeps running even at depth 0 (gain stays 1).
        active = on && (this.depth > BYPASS_EPSILON || noiseGain > 0f)
    }

    fun flush() {
        phase = 0.0
        noiseSeed = NOISE_SEED
        noiseLp.fill(0f)
    }

    /** remixfx_lfo_phase_sync edge: restart the beat LFO from zero. */
    fun resetPhase() {
        phase = 0.0
    }

    fun process(input: Float, channel: Int, sampleRate: Int, lastChannel: Boolean): Float {
        if (!active) return input
        val waveform = sin(phase)
        val open = ((waveform - lower) / (upper - lower)).coerceIn(0.0, 1.0)
        val gain = (1.0 - depth * (1.0 - open)).toFloat()
        var output = input * gain
        if (noiseGain > 0f) {
            // TahoeDsp27 gater noise layer: one xorshift sample per channel, one-pole low-passed
            // with the cutoff knob itself as the coefficient, added scaled by noiseGain * gate gain.
            val index = channel and 1
            val noise = nextNoise()
            noiseLp[index] += (noise - noiseLp[index]) * noiseCutoff
            output += noiseLp[index] * noiseGain * gain
        }
        if (lastChannel) {
            phase += increment
            if (phase >= 2.0 * PI) phase -= 2.0 * PI
        }
        return output
    }

    /** xorshift32 (13/17/5) with the Java seed 0x13579BDF; return (int >> 8) / 2^23. */
    private fun nextNoise(): Float {
        var x = noiseSeed
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        noiseSeed = x
        return (x shr 8) * (1.0f / 8388608.0f)
    }

    companion object {
        const val BYPASS_EPSILON: Float = 0.0001f
        private const val NOISE_SEED: Int = 0x13579BDF
    }
}

/**
 * AURemixFX repeater, ported from And-Mix TahoeDsp27.java (updateRepeater + the repeater block):
 *  - loop length = REPEATER_BEATS[round(remixfx_repeater_rate)] beats
 *    (8, 4, 2, 1, 0.5, 0.25, 0.125, 0.0625 beats). The earlier version looped "one beat / rate",
 *    which is only equal at rate 3 (1 beat);
 *  - the dry/wet pair is equal-power: dry = cos(mix*pi/2), wet = sin(mix*pi/2) (dry = 0 at mix 1),
 *    smoothed with a 2 ms one-pole (repSmoothAlpha = 1 - exp(-1/(sr*0.002)));
 *  - the first loop is captured, then played back in place of the live signal; rate/bpm changes
 *    restart the capture. Not modelled: the C's 2 ms raised-cosine splice at the loop wrap and
 *    the repActive/capture cursor carry-over on a rate change.
 */
internal class AutoMixRepeaterDsp {
    private var sampleRate = 0
    private var channelCount = 0
    private var loopSamples = 0
    private var dryGain = 1f
    private var wetGain = 0f
    private var active = false
    private var phase = 0
    private var capturing = true
    private var drySmoothed = 1f
    private var wetSmoothed = 0f
    private var smoothAlpha = 1f
    private var buffers = emptyArray<FloatArray>()

    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        buffers = Array(channelCount) { FloatArray(0) }
        loopSamples = 0
        phase = 0
        capturing = true
        active = false
        drySmoothed = 1f
        wetSmoothed = 0f
        dryGain = 1f
        wetGain = 0f
        smoothAlpha = (1.0 - exp(-1.0 / max(1.0, sampleRate * 0.002))).toFloat()
    }

    fun apply(bpm: Float, rate: Float, mix: Float, on: Boolean) {
        val safeBpm = if (bpm.isFinite() && bpm > 20f && bpm < 300f) bpm else 120f
        val beatFrames = 60.0 * sampleRate / safeBpm
        val index = rate.roundToInt().coerceIn(0, REMIX_REPEATER_BEATS.size - 1)
        val newLoop = max(32, (REMIX_REPEATER_BEATS[index] * beatFrames).roundToInt())
        val clampedMix = mix.coerceIn(0f, 1f)
        val newActive = on && clampedMix > BYPASS_EPSILON && sampleRate > 0
        val mixAngle = clampedMix * (PI / 2.0)
        dryGain = if (clampedMix >= 1f) 0f else cos(mixAngle).toFloat()
        wetGain = sin(mixAngle).toFloat()
        val changed = newLoop != loopSamples || newActive != active
        active = newActive
        if (newLoop != loopSamples) {
            loopSamples = newLoop
            buffers = Array(channelCount) { FloatArray(newLoop) }
        }
        if (changed) {
            phase = 0
            capturing = true
            drySmoothed = 1f
            wetSmoothed = 0f
        }
    }

    fun flush() {
        buffers.forEach { it.fill(0f) }
        phase = 0
        capturing = true
        drySmoothed = 1f
        wetSmoothed = 0f
    }

    fun process(input: Float, channel: Int): Float {
        if (!active || channelCount <= 0 || channel >= buffers.size || loopSamples <= 0) return input
        val buffer = buffers[channel]
        if (phase >= buffer.size) phase = 0
        if (capturing) buffer[phase] = input
        val looped = buffer[phase]
        val output = if (capturing) input else input * drySmoothed + looped * wetSmoothed
        if (channel == channelCount - 1) {
            val targetDry = if (active) dryGain else 1f
            val targetWet = if (active) wetGain else 0f
            drySmoothed += smoothAlpha * (targetDry - drySmoothed)
            wetSmoothed += smoothAlpha * (targetWet - wetSmoothed)
            phase += 1
            if (phase >= loopSamples) {
                phase = 0
                capturing = false
            }
        }
        return output
    }

    companion object {
        const val BYPASS_EPSILON: Float = 0.0001f
    }
}

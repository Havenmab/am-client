package com.ljyh.mei.playback

import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * REMIX_FX gater: a rhythmic amplitude gate. The style's rate is taken as cycles per second and
 * depth (0..1) as how far the gate closes; the gate shape is a smoothed square so opening/closing
 * does not click. The noise parameters (gater_noise_*) are not modelled.
 */
internal class AutoMixGaterDsp {
    private var rate = 7f
    private var depth = 0f
    private var phase = 0f
    private var active = false

    fun apply(rateHz: Float, depth: Float, on: Boolean) {
        rate = rateHz.coerceIn(0.5f, 30f)
        this.depth = depth.coerceIn(0f, 1f)
        active = on && this.depth > BYPASS_EPSILON
    }

    fun flush() {
        phase = 0f
    }

    fun process(input: Float, channel: Int, sampleRate: Int, lastChannel: Boolean): Float {
        if (!active || sampleRate <= 0) return input
        val wave = sin(2.0 * PI * phase).toFloat()
        val gate = (wave * 2f).coerceIn(-1f, 1f) * 0.5f + 0.5f
        val output = input * (1f - depth * gate)
        if (lastChannel) {
            phase += rate / sampleRate
            if (phase >= 1f) phase -= 1f
        }
        return output
    }

    companion object {
        const val BYPASS_EPSILON: Float = 0.0001f
    }
}

/**
 * REMIX_FX repeater: a beat repeat. When it switches on, the next loop is captured and then played
 * back in place of the live signal (blended by mix while the second pass is captured).
 *
 * The style's repeater_rate (1..5) is read as "loop = one beat / rate": the style steps the rate
 * 1 -> 2 -> 3 -> 4 -> 5 right before the end (Dance - Repeater), i.e. the repeat speeds up. This is
 * an approximation: only the style values were recovered, not the native AURemixFX parameter map.
 */
internal class AutoMixRepeaterDsp {
    private var sampleRate = 0
    private var channelCount = 0
    private var loopSamples = 0
    private var mix = 0f
    private var active = false
    private var phase = 0
    private var capturing = true
    private var buffers = emptyArray<FloatArray>()

    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        buffers = Array(channelCount) { FloatArray(0) }
        loopSamples = 0
        phase = 0
        capturing = true
        active = false
    }

    fun apply(bpm: Float, rate: Float, mix: Float, on: Boolean) {
        val newActive = on && mix > 0.0001f
        val safeBpm = if (bpm.isFinite() && bpm > 20f && bpm < 300f) bpm else 120f
        val beatSeconds = 60f / safeBpm
        val newLoop = max(32, (beatSeconds / rate.coerceIn(1f, 8f) * sampleRate).roundToInt())
        val changed = newLoop != loopSamples || newActive != active
        this.mix = mix.coerceIn(0f, 1f)
        active = newActive
        if (newLoop != loopSamples) {
            loopSamples = newLoop
            buffers = Array(channelCount) { FloatArray(newLoop) }
        }
        if (changed) {
            phase = 0
            capturing = true
        }
    }

    fun flush() {
        buffers.forEach { it.fill(0f) }
        phase = 0
        capturing = true
    }

    fun process(input: Float, channel: Int): Float {
        if (!active || channelCount <= 0 || channel >= buffers.size || loopSamples <= 0) return input
        val buffer = buffers[channel]
        if (phase >= buffer.size) phase = 0
        if (capturing) buffer[phase] = input
        val looped = buffer[phase]
        val output = if (capturing) looped else looped * mix + input * (1f - mix)
        if (channel == channelCount - 1) {
            phase += 1
            if (phase >= loopSamples) {
                phase = 0
                capturing = false
            }
        }
        return output
    }
}

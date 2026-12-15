package com.ljyh.mei.playback

import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * REMIX_FX flanger: a short modulated delay line per channel with feedback and a mix control.
 *
 * The style's parameters map as: rate = LFO Hz, depth = fraction of the delay range swept by the
 * LFO, center = resting point inside the range (0..1), feedback 0..1, mix 0..1 (dry/wet).
 * The delay range is 0.5..10 ms; the mapping of the native AURemixFX parameters is an
 * approximation, only the style values were recovered.
 */
internal class AutoMixFlangerDsp {
    private var sampleRate = 0
    private var channelCount = 0
    private var rate = 2f
    private var depth = 0.3f
    private var feedback = 0.5f
    private var center = 0.5f
    private var mix = 0f
    private var channels = emptyArray<Channel>()
    private var active = false

    private class Channel(sampleRate: Int) {
        val buffer = FloatArray(max(8, (sampleRate * MAX_DELAY_SECONDS).toInt()))
        var cursor = 0
    }

    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        channels = Array(channelCount) { Channel(sampleRate) }
    }

    fun apply(rateHz: Float, depth: Float, feedback: Float, center: Float, mix: Float, on: Boolean) {
        rate = rateHz.coerceIn(0.05f, 20f)
        this.depth = depth.coerceIn(0f, 1f)
        this.feedback = feedback.coerceIn(0f, 0.95f)
        this.center = center.coerceIn(0f, 1f)
        this.mix = mix.coerceIn(0f, 1f)
        active = on && this.mix > BYPASS_EPSILON
    }

    fun flush() {
        channels.forEach { it.buffer.fill(0f); it.cursor = 0 }
    }

    fun process(input: Float, channel: Int, phase: Float): Float {
        if (!active || channelCount <= 0 || channel >= channels.size) return input
        val state = channels[channel]
        val buffer = state.buffer
        val maxDelaySamples = buffer.size - 2f
        val lfo = sin(2.0 * PI * phase).toFloat()
        val delaySamples = ((center + depth * lfo) * maxDelaySamples)
            .coerceIn(1f, maxDelaySamples)
        var readIndex = state.cursor - delaySamples
        if (readIndex < 0f) readIndex += buffer.size
        val base = readIndex.toInt()
        val fraction = readIndex - base
        val next = if (base + 1 >= buffer.size) 0 else base + 1
        val delayed = buffer[base] + (buffer[next] - buffer[base]) * fraction
        buffer[state.cursor] = input + delayed * feedback
        state.cursor = if (state.cursor + 1 >= buffer.size) 0 else state.cursor + 1
        return input * (1f - mix) + delayed * mix
    }

    /** Advances the shared LFO phase by one frame; call once per frame, not per channel. */
    fun advance(phase: Float): Float {
        val next = phase + rate / sampleRate
        return if (next >= 1f) next - 1f else next
    }

    companion object {
        const val MAX_DELAY_SECONDS: Float = 0.01f
        const val BYPASS_EPSILON: Float = 0.0001f
    }
}

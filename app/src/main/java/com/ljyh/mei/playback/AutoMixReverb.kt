package com.ljyh.mei.playback

import kotlin.math.max
import kotlin.math.pow

/**
 * A small Schroeder-style reverb (4 damped combs + 2 all-pass per channel) for the REMIX_FX
 * reverb: send -> reverb -> dry/wet. Comb feedback follows the style's decay time (RT60 style,
 * g = 10^(-3 * delay / decaySeconds)); the comb delays are the classic Freeverb lengths scaled to
 * the output sample rate.
 */
internal class AutoMixReverbDsp {
    private var sampleRate = 0
    private var channelCount = 0
    private var seconds = 2f
    private var channels = emptyArray<Channel>()
    private val feedback = FloatArray(COMB_COUNT)

    private class Channel(sampleRate: Int) {
        val comb = Array(COMB_COUNT) { FloatArray(scaled(BASE_COMB[it], sampleRate)) }
        val combIndex = IntArray(COMB_COUNT)
        val combLowPass = FloatArray(COMB_COUNT)
        val allpass = Array(ALLPASS_COUNT) { FloatArray(scaled(BASE_ALLPASS[it], sampleRate)) }
        val allpassIndex = IntArray(ALLPASS_COUNT)
    }

    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        channels = Array(channelCount) { Channel(sampleRate) }
        recomputeFeedback()
    }

    fun apply(reverbSeconds: Float) {
        seconds = reverbSeconds.coerceIn(0.1f, 12f)
        if (sampleRate > 0) recomputeFeedback()
    }

    fun flush() {
        channels.forEach { channel ->
            channel.comb.forEach { it.fill(0f) }
            channel.combIndex.fill(0)
            channel.combLowPass.fill(0f)
            channel.allpass.forEach { it.fill(0f) }
            channel.allpassIndex.fill(0)
        }
    }

    fun process(input: Float, channel: Int): Float {
        if (channelCount <= 0 || channel >= channels.size) return 0f
        val state = channels[channel]
        var sum = 0f
        for (index in 0 until COMB_COUNT) {
            val buffer = state.comb[index]
            val cursor = state.combIndex[index]
            val delayed = buffer[cursor]
            state.combLowPass[index] += DAMPING * (delayed - state.combLowPass[index])
            buffer[cursor] = input + state.combLowPass[index] * feedback[index]
            state.combIndex[index] = if (cursor + 1 >= buffer.size) 0 else cursor + 1
            sum += delayed
        }
        var value = sum / COMB_COUNT
        for (index in 0 until ALLPASS_COUNT) {
            val buffer = state.allpass[index]
            val cursor = state.allpassIndex[index]
            val delayed = buffer[cursor]
            buffer[cursor] = value + delayed * 0.5f
            state.allpassIndex[index] = if (cursor + 1 >= buffer.size) 0 else cursor + 1
            value = delayed - value
        }
        return value
    }

    private fun recomputeFeedback() {
        for (index in 0 until COMB_COUNT) {
            val delaySeconds = scaled(BASE_COMB[index], sampleRate).toFloat() / sampleRate
            feedback[index] = 10.0.pow(-3.0 * delaySeconds / seconds).toFloat().coerceIn(0f, 0.98f)
        }
    }

    private companion object {
        const val COMB_COUNT = 4
        const val ALLPASS_COUNT = 2
        const val DAMPING = 0.35f
        val BASE_COMB = intArrayOf(1116, 1277, 1422, 1557)
        val BASE_ALLPASS = intArrayOf(556, 441)

        fun scaled(samplesAt44k: Int, sampleRate: Int): Int =
            max(8, (samplesAt44k.toLong() * sampleRate / 44_100).toInt())
    }
}

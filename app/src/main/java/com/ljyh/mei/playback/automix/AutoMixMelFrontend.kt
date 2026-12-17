package com.ljyh.mei.playback.automix

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Mel front-end for the MusicUnderstanding models (StructuralFeatures / InstrumentActivity).
 *
 * Parameters come from each model's metadata.json: 24 kHz mono, window 2048 (periodic Hann),
 * hop 1200, HTK mel filters, fmin 27.5, fmax 12000, and the feature is dB:
 * 10*log10(power) with power = |rfft|^2 / n_fft. The n_fft normalisation and the dB scale are
 * what the in-graph normalizer expects (running mean around -30 dB, clip at -50 dB).
 *
 * The arithmetic mirrors model-conversion/mel_frontend.py 1:1; AutoMixMelFrontendTest pins the
 * Kotlin result to a reference computed there.
 */
internal object AutoMixMelFrontend {
    const val SAMPLE_RATE = 24_000
    const val N_FFT = 2048
    const val HOP = 1200
    const val FMIN = 27.5
    const val FMAX = 12_000.0
    const val N_BINS = N_FFT / 2 + 1
    const val FRAME_SECONDS = HOP.toDouble() / SAMPLE_RATE

    /** The periodic Hann window (torchaudio/torch default). */
    private val window = DoubleArray(N_FFT) { 0.5 - 0.5 * cos(2.0 * PI * it / N_FFT) }

    private class Filter(val start: Int, val weights: FloatArray)

    private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)

    private fun melToHz(mel: Double): Double = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

    private fun buildFilters(nMel: Int): Array<Filter> {
        val mels = DoubleArray(nMel + 2) { hzToMel(FMIN) + (hzToMel(FMAX) - hzToMel(FMIN)) * it / (nMel + 1) }
        val hz = DoubleArray(nMel + 2) { melToHz(mels[it]) }
        val bins = IntArray(nMel + 2) { floor((N_FFT + 1) * hz[it] / SAMPLE_RATE).toInt() }
        return Array(nMel) { i ->
            var l = bins[i]
            var c = bins[i + 1]
            var r = bins[i + 2]
            if (c <= l) c = l + 1
            if (r <= c) r = c + 1
            val upper = min(r, N_BINS)
            val weights = FloatArray(max(0, upper - l))
            for (j in l until min(c, N_BINS)) {
                weights[j - l] = (j - l).toFloat() / max(1, c - l)
            }
            for (j in c until min(r, N_BINS)) {
                weights[j - l] = (r - j).toFloat() / max(1, r - c)
            }
            Filter(l, weights)
        }
    }

    /** np.interp-style linear resampling; identity when the rates are equal. */
    fun resample(input: FloatArray, fromRate: Int, toRate: Int = SAMPLE_RATE): FloatArray {
        if (fromRate == toRate || input.isEmpty()) return input
        val outLength = (input.size.toDouble() * toRate / fromRate).roundToInt()
        val out = FloatArray(outLength)
        val step = fromRate.toDouble() / toRate
        for (index in 0 until outLength) {
            val position = index * step
            val left = floor(position).toInt().coerceAtMost(input.size - 1)
            val fraction = (position - left).toFloat()
            out[index] = if (left + 1 < input.size) {
                input[left] + (input[left + 1] - input[left]) * fraction
            } else {
                input[left]
            }
        }
        return out
    }

    /**
     * Returns a row-major [frames, nMel] dB mel spectrogram. [audio] must already be at
     * [SAMPLE_RATE]; use [resample] for anything else.
     */
    fun mel(audio: FloatArray, nMel: Int = 256): FloatArray {
        require(audio.isNotEmpty()) { "mel front-end needs audio" }
        val frames = frameCount(audio.size)
        val filters = buildFilters(nMel)
        val re = DoubleArray(N_FFT)
        val im = DoubleArray(N_FFT)
        val power = DoubleArray(N_BINS)
        val output = FloatArray(frames * nMel)
        for (frame in 0 until frames) {
            val offset = frame * HOP - N_FFT / 2
            for (index in 0 until N_FFT) {
                re[index] = sampleReflected(audio, offset + index).toDouble() * window[index]
                im[index] = 0.0
            }
            fft(re, im)
            for (bin in 0 until N_BINS) {
                power[bin] = (re[bin] * re[bin] + im[bin] * im[bin]) / N_FFT
            }
            for (mel in 0 until nMel) {
                val filter = filters[mel]
                var sum = 0.0
                for (k in filter.weights.indices) {
                    val bin = filter.start + k
                    if (bin >= 0 && bin < N_BINS) sum += power[bin] * filter.weights[k]
                }
                output[frame * nMel + mel] = (10.0 * log10(max(sum, 1e-10))).toFloat()
            }
        }
        return output
    }

    fun frameCount(samples: Int): Int = 1 + (samples + N_FFT - N_FFT) / HOP

    /** numpy's reflect padding (edge sample not repeated), read without copying the audio. */
    private fun sampleReflected(input: FloatArray, index: Int): Float {
        var source = index
        if (source < 0) source = -source
        if (source >= input.size) source = 2 * input.size - 2 - source
        return input[source.coerceIn(0, input.size - 1)]
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var length = 2
        while (length <= n) {
            val angle = -2.0 * PI / length
            val wRe = cos(angle)
            val wIm = sin(angle)
            var start = 0
            while (start < n) {
                var curRe = 1.0
                var curIm = 0.0
                for (k in 0 until length / 2) {
                    val a = start + k
                    val b = a + length / 2
                    val vRe = re[b] * curRe - im[b] * curIm
                    val vIm = re[b] * curIm + im[b] * curRe
                    re[b] = re[a] - vRe
                    im[b] = im[a] - vIm
                    re[a] += vRe
                    im[a] += vIm
                    val nextRe = curRe * wRe - curIm * wIm
                    curIm = curRe * wIm + curIm * wRe
                    curRe = nextRe
                }
                start += length
            }
            length = length shl 1
        }
    }
}

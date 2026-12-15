package com.ljyh.mei.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import com.ljyh.mei.playback.automix.AutoMixFilterKind
import com.ljyh.mei.playback.automix.AutoMixStyle8Filter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/** Which filter values a transition wants on one deck; the DSPGraph defaults bypass both filters. */
data class AutoMixFilterSettings(
    val lowPassHz: Float = AutoMixFilterState.DEFAULT_LOW_PASS_HZ,
    val lowPassResonance: Float = 0f,
    val highPassHz: Float = AutoMixFilterState.DEFAULT_HIGH_PASS_HZ,
    /** hp_reso: dB resonance of the main high-pass (Q = 10^(reso*0.05)); 0 is Q 1. */
    val highPassResonance: Float = 0f,
    /** REMIX_FX filter A/B: cutoff in Hz; 0 means the filter is off. type 0 = low-pass, 1 = high-pass. */
    val remixFilterAHz: Float = 0f,
    val remixFilterAHighPass: Boolean = false,
    val remixFilterAResonance: Float = 0f,
    val remixFilterBHz: Float = 0f,
    val remixFilterBHighPass: Boolean = false,
    val remixFilterBResonance: Float = 0f,
)

/**
 * The live filter settings of one deck: the AutoMix transition loop writes it, the audio thread
 * reads it. Only the three volatile floats cross the threads; a 20 ms envelope tolerates reading a
 * mix of two adjacent writes.
 */
class AutoMixFilterState {
    @Volatile var lowPassHz: Float = DEFAULT_LOW_PASS_HZ
    @Volatile var lowPassResonance: Float = 0f
    @Volatile var highPassHz: Float = DEFAULT_HIGH_PASS_HZ
    @Volatile var highPassResonance: Float = 0f
    @Volatile var remixFilterAHz: Float = 0f
    @Volatile var remixFilterAHighPass: Boolean = false
    @Volatile var remixFilterAResonance: Float = 0f
    @Volatile var remixFilterBHz: Float = 0f
    @Volatile var remixFilterBHighPass: Boolean = false
    @Volatile var remixFilterBResonance: Float = 0f

    fun apply(settings: AutoMixFilterSettings) {
        lowPassHz = settings.lowPassHz
        lowPassResonance = settings.lowPassResonance
        highPassHz = settings.highPassHz
        highPassResonance = settings.highPassResonance
        remixFilterAHz = settings.remixFilterAHz
        remixFilterAHighPass = settings.remixFilterAHighPass
        remixFilterAResonance = settings.remixFilterAResonance
        remixFilterBHz = settings.remixFilterBHz
        remixFilterBHighPass = settings.remixFilterBHighPass
        remixFilterBResonance = settings.remixFilterBResonance
    }

    fun reset() = apply(AutoMixFilterSettings())

    fun snapshot(): AutoMixFilterSettings = AutoMixFilterSettings(
        lowPassHz = lowPassHz,
        lowPassResonance = lowPassResonance,
        highPassHz = highPassHz,
        highPassResonance = highPassResonance,
        remixFilterAHz = remixFilterAHz,
        remixFilterAHighPass = remixFilterAHighPass,
        remixFilterAResonance = remixFilterAResonance,
        remixFilterBHz = remixFilterBHz,
        remixFilterBHighPass = remixFilterBHighPass,
        remixFilterBResonance = remixFilterBResonance,
    )

    companion object {
        const val DEFAULT_LOW_PASS_HZ: Float = 22_000f
        const val DEFAULT_HIGH_PASS_HZ: Float = 10f

        /** A cutoff this high is the DSPGraph default: the filter is left alone (bypassed). */
        const val LOW_PASS_BYPASS_HZ: Float = 19_500f
        const val HIGH_PASS_BYPASS_HZ: Float = 15f
    }
}

/**
 * Apple's Tahoe biquad coefficients, already divided by a0.
 *
 * The design is the DSP graph's (And-Mix apple-schedule/style8_filter.c, ported as
 * [AutoMixStyle8Filter]): normalized = 2*max(cutoff,10)/sampleRate; angle = min(normalized,0.99)*pi;
 * Q = 10^(resonance*0.05) (resonance 0..1); omega = min(angle, 3.1101767270538954);
 * alpha = sin(omega)/(2Q); a1 = -2cos(omega)/(1+alpha); a2 = (1-alpha)/(1+alpha);
 * b0 = b2 = numerator/(1+alpha); b1 = middle/(1+alpha) with
 * numerator = (1-cos)/2 (LP) or (1+cos)/2 (HP) and middle = +/-2*numerator.
 *
 * This replaces the earlier RBJ guess (Q = 0.7071 + resonance*9.3, cutoff clamped at 0.45*fs).
 * The field order stays (b0, b1, b2, a1, a2) for the existing callers/tests.
 */
internal data class AutoMixBiquadCoefficients(
    val b0: Float,
    val b1: Float,
    val b2: Float,
    val a1: Float,
    val a2: Float,
) {
    companion object {
        val PASSTHROUGH = AutoMixBiquadCoefficients(1f, 0f, 0f, 0f, 0f)

        fun lowPass(cutoffHz: Double, resonance: Double, sampleRate: Int): AutoMixBiquadCoefficients =
            of(AutoMixFilterKind.LOWPASS, cutoffHz, resonance, sampleRate)

        fun highPass(cutoffHz: Double, resonance: Double, sampleRate: Int): AutoMixBiquadCoefficients =
            of(AutoMixFilterKind.HIGHPASS, cutoffHz, resonance, sampleRate)

        /**
         * AURemixFX Filter A/B (And-Mix TahoeDsp27.configureRemixFilter, 0x2ad623e70..0x2ad623f44):
         * type 0 = LP, 1 = HP (type 2, the combined DJ LP/HP, is not sampled by the bridge), and
         * resonance is a 0..0.95 factor mapped to Q = 0.70710678 / (1 - 0.82 * resonance), not the
         * dB formula of the main lane filters.
         */
        fun remix(highPass: Boolean, cutoffHz: Double, resonance: Double, sampleRate: Int): AutoMixBiquadCoefficients {
            if (sampleRate <= 0 || cutoffHz <= 0.0) return PASSTHROUGH
            val clamped = resonance.coerceIn(0.0, 0.95)
            val q = 0.70710678 / (1.0 - 0.82 * clamped)
            val apple = AutoMixStyle8Filter.coefficientsForQ(
                kind = if (highPass) AutoMixFilterKind.HIGHPASS else AutoMixFilterKind.LOWPASS,
                cutoff = cutoffHz.toFloat(),
                q = q,
                sampleRate = sampleRate.toDouble(),
            )
            return AutoMixBiquadCoefficients(
                b0 = apple[2].toFloat(), b1 = apple[3].toFloat(), b2 = apple[4].toFloat(),
                a1 = apple[0].toFloat(), a2 = apple[1].toFloat(),
            )
        }

        /**
         * A cutoff <= 0 means "this filter is off" for the AutoMix settings; the Apple formula
         * itself clamps the cutoff to at least 10 Hz.
         */
        private fun of(
            kind: AutoMixFilterKind,
            cutoffHz: Double,
            resonance: Double,
            sampleRate: Int,
        ): AutoMixBiquadCoefficients {
            if (sampleRate <= 0 || cutoffHz <= 0.0) return PASSTHROUGH
            val apple = AutoMixStyle8Filter.coefficients(
                kind = kind,
                cutoff = cutoffHz.toFloat(),
                resonance = resonance.toFloat(),
                sampleRate = sampleRate.toDouble(),
            )
            // Apple order is a1, a2, b0, b1, b2.
            return AutoMixBiquadCoefficients(
                b0 = apple[2].toFloat(),
                b1 = apple[3].toFloat(),
                b2 = apple[4].toFloat(),
                a1 = apple[0].toFloat(),
                a2 = apple[1].toFloat(),
            )
        }
    }
}

/**
 * One channel of the Apple direct-form-I biquad (the C's am_apple_style8_filter_process):
 *   y[n] = b0*x[n] + b1*x[n-1] + b2*x[n-2] - a1*y[n-1] - a2*y[n-2]
 * with the two previous inputs/outputs kept in double precision, as in the reference.
 */
internal class AutoMixBiquadState {
    private var x1: Double = 0.0
    private var x2: Double = 0.0
    private var y1: Double = 0.0
    private var y2: Double = 0.0

    fun process(input: Float, coefficients: AutoMixBiquadCoefficients): Float {
        val x = input.toDouble()
        val y = coefficients.b0 * x + coefficients.b1 * x1 + coefficients.b2 * x2 -
            coefficients.a1 * y1 - coefficients.a2 * y2
        x2 = x1
        x1 = x
        y2 = y1
        y1 = y
        return y.toFloat()
    }

    fun reset() {
        x1 = 0.0
        x2 = 0.0
        y1 = 0.0
        y2 = 0.0
    }
}

/**
 * The AutoMix style filters (LOW_PASS / HI_PASS lanes) as a per-deck audio processor.
 *
 * It is inserted next to [TenBandEqualizerProcessor] on both decks; the transition loop writes
 * cutoffs into the deck's [AutoMixFilterState] and this processor applies a low-pass and a
 * high-pass biquad. Values at (or past) the DSPGraph defaults bypass the matching filter, so a deck
 * with no transition running is bit-transparent.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AutoMixFilterProcessor(
    private val state: AutoMixFilterState,
) : BaseAudioProcessor() {
    private var sampleRate = 0
    private var channelCount = 0
    private var encoding = C.ENCODING_INVALID
    private var applied: AutoMixFilterSettings? = null
    private var appliedSampleRate = 0
    private var bypassed = true
    private var lowPassActive = false
    private var highPassActive = false
    private var remixFilterAActive = false
    private var remixFilterBActive = false
    private var lowPass = AutoMixBiquadCoefficients.PASSTHROUGH
    private var highPass = AutoMixBiquadCoefficients.PASSTHROUGH
    private var remixFilterA = AutoMixBiquadCoefficients.PASSTHROUGH
    private var remixFilterB = AutoMixBiquadCoefficients.PASSTHROUGH
    private var lowPassState = arrayOf<AutoMixBiquadState>()
    private var highPassState = arrayOf<AutoMixBiquadState>()
    private var remixFilterAState = arrayOf<AutoMixBiquadState>()
    private var remixFilterBState = arrayOf<AutoMixBiquadState>()
    private var channelCursor = 0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding !in setOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding
        lowPassState = Array(channelCount) { AutoMixBiquadState() }
        highPassState = Array(channelCount) { AutoMixBiquadState() }
        remixFilterAState = Array(channelCount) { AutoMixBiquadState() }
        remixFilterBState = Array(channelCount) { AutoMixBiquadState() }
        channelCursor = 0
        appliedSampleRate = 0
        applied = null
        bypassed = true
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return

        val output = replaceOutputBuffer(inputBuffer.remaining()).order(ByteOrder.nativeOrder())
        inputBuffer.order(ByteOrder.nativeOrder())
        refreshConfiguration()
        if (bypassed) {
            output.put(inputBuffer)
            output.flip()
            return
        }
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> while (inputBuffer.remaining() >= Float.SIZE_BYTES) {
                output.putFloat(process(inputBuffer.float, channelCursor))
                channelCursor = (channelCursor + 1) % channelCount
            }
            C.ENCODING_PCM_16BIT -> while (inputBuffer.remaining() >= Short.SIZE_BYTES) {
                val sample = inputBuffer.short / Short.MAX_VALUE.toFloat()
                val rendered = (process(sample, channelCursor).coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()
                output.putShort(rendered)
                channelCursor = (channelCursor + 1) % channelCount
            }
        }
        output.flip()
    }

    override fun onFlush() {
        lowPassState.forEach { it.reset() }
        highPassState.forEach { it.reset() }
        remixFilterAState.forEach { it.reset() }
        remixFilterBState.forEach { it.reset() }
        channelCursor = 0
    }

    override fun onReset() {
        sampleRate = 0
        channelCount = 0
        encoding = C.ENCODING_INVALID
        applied = null
        appliedSampleRate = 0
        bypassed = true
        lowPassActive = false
        highPassActive = false
        remixFilterAActive = false
        remixFilterBActive = false
        lowPass = AutoMixBiquadCoefficients.PASSTHROUGH
        highPass = AutoMixBiquadCoefficients.PASSTHROUGH
        remixFilterA = AutoMixBiquadCoefficients.PASSTHROUGH
        remixFilterB = AutoMixBiquadCoefficients.PASSTHROUGH
        lowPassState = arrayOf()
        highPassState = arrayOf()
        remixFilterAState = arrayOf()
        remixFilterBState = arrayOf()
        channelCursor = 0
    }

    private fun refreshConfiguration() {
        val settings = state.snapshot()
        if (settings == applied && sampleRate == appliedSampleRate) return
        applied = settings
        appliedSampleRate = sampleRate

        val wasLowPassActive = lowPassActive
        val wasHighPassActive = highPassActive
        val wasRemixFilterAActive = remixFilterAActive
        val wasRemixFilterBActive = remixFilterBActive
        val maxCutoff = min(AutoMixFilterState.LOW_PASS_BYPASS_HZ, sampleRate * 0.45f)
        lowPassActive = settings.lowPassHz < maxCutoff
        highPassActive = settings.highPassHz > AutoMixFilterState.HIGH_PASS_BYPASS_HZ &&
            settings.highPassHz < sampleRate * 0.45f
        // TahoeDsp27.configureRemixFilter: a low-pass is active below 19.5 kHz, a high-pass above
        // 22 Hz (the thresholds the native effect reports as enabled).
        remixFilterAActive = remixFilterEnabled(settings.remixFilterAHz, settings.remixFilterAHighPass)
        remixFilterBActive = remixFilterEnabled(settings.remixFilterBHz, settings.remixFilterBHighPass)
        bypassed = !lowPassActive && !highPassActive && !remixFilterAActive && !remixFilterBActive

        lowPass = if (lowPassActive) {
            AutoMixBiquadCoefficients.lowPass(settings.lowPassHz.toDouble(), settings.lowPassResonance.toDouble(), sampleRate)
        } else {
            AutoMixBiquadCoefficients.PASSTHROUGH
        }
        highPass = if (highPassActive) {
            AutoMixBiquadCoefficients.highPass(settings.highPassHz.toDouble(), settings.highPassResonance.toDouble(), sampleRate)
        } else {
            AutoMixBiquadCoefficients.PASSTHROUGH
        }
        remixFilterA = remixCoefficients(settings.remixFilterAHz, settings.remixFilterAHighPass, settings.remixFilterAResonance)
        remixFilterB = remixCoefficients(settings.remixFilterBHz, settings.remixFilterBHighPass, settings.remixFilterBResonance)
        // The envelope moves cutoffs every 20 ms. The coefficients change, but the delay memory
        // must carry over; resetting it on every tick would restart the filter from zero 50 times a
        // second. Only a filter switching back on starts from clean memory.
        if (lowPassActive && !wasLowPassActive) lowPassState.forEach { it.reset() }
        if (highPassActive && !wasHighPassActive) highPassState.forEach { it.reset() }
        if (remixFilterAActive && !wasRemixFilterAActive) remixFilterAState.forEach { it.reset() }
        if (remixFilterBActive && !wasRemixFilterBActive) remixFilterBState.forEach { it.reset() }
    }

    private fun remixFilterEnabled(hertz: Float, highPass: Boolean): Boolean =
        if (highPass) hertz > 22f else hertz > 0f && hertz < 19_500f

    private fun remixCoefficients(hertz: Float, highPass: Boolean, resonance: Float): AutoMixBiquadCoefficients {
        if (hertz <= 0f) return AutoMixBiquadCoefficients.PASSTHROUGH
        return AutoMixBiquadCoefficients.remix(highPass, hertz.toDouble(), resonance.toDouble(), sampleRate)
    }

    private fun process(input: Float, channel: Int): Float {
        var value = input
        if (lowPassActive) value = lowPassState[channel].process(value, lowPass)
        if (highPassActive) value = highPassState[channel].process(value, highPass)
        if (remixFilterAActive) value = remixFilterAState[channel].process(value, remixFilterA)
        if (remixFilterBActive) value = remixFilterBState[channel].process(value, remixFilterB)
        return value
    }
}

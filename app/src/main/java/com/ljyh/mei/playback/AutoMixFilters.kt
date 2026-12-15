package com.ljyh.mei.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Which filter values a transition wants on one deck; the DSPGraph defaults bypass both filters. */
data class AutoMixFilterSettings(
    val lowPassHz: Float = AutoMixFilterState.DEFAULT_LOW_PASS_HZ,
    val lowPassResonance: Float = 0f,
    val highPassHz: Float = AutoMixFilterState.DEFAULT_HIGH_PASS_HZ,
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

/** RBJ biquad coefficients, normalised by a0. */
internal data class AutoMixBiquadCoefficients(
    val b0: Float,
    val b1: Float,
    val b2: Float,
    val a1: Float,
    val a2: Float,
) {
    companion object {
        val PASSTHROUGH = AutoMixBiquadCoefficients(1f, 0f, 0f, 0f, 0f)

        fun lowPass(cutoffHz: Double, resonance: Double, sampleRate: Int): AutoMixBiquadCoefficients {
            if (sampleRate <= 0 || cutoffHz <= 0.0 || cutoffHz >= sampleRate * 0.45) return PASSTHROUGH
            val w0 = 2.0 * PI * cutoffHz / sampleRate
            val alpha = sin(w0) / (2.0 * qOf(resonance))
            val cosW0 = cos(w0)
            val a0 = 1.0 + alpha
            return AutoMixBiquadCoefficients(
                b0 = ((1.0 - cosW0) * 0.5 / a0).toFloat(),
                b1 = ((1.0 - cosW0) / a0).toFloat(),
                b2 = ((1.0 - cosW0) * 0.5 / a0).toFloat(),
                a1 = (-2.0 * cosW0 / a0).toFloat(),
                a2 = ((1.0 - alpha) / a0).toFloat(),
            )
        }

        fun highPass(cutoffHz: Double, resonance: Double, sampleRate: Int): AutoMixBiquadCoefficients {
            if (sampleRate <= 0 || cutoffHz <= 0.0 || cutoffHz >= sampleRate * 0.45) return PASSTHROUGH
            val w0 = 2.0 * PI * cutoffHz / sampleRate
            val alpha = sin(w0) / (2.0 * qOf(resonance))
            val cosW0 = cos(w0)
            val a0 = 1.0 + alpha
            return AutoMixBiquadCoefficients(
                b0 = ((1.0 + cosW0) * 0.5 / a0).toFloat(),
                b1 = (-(1.0 + cosW0) / a0).toFloat(),
                b2 = ((1.0 + cosW0) * 0.5 / a0).toFloat(),
                a1 = (-2.0 * cosW0 / a0).toFloat(),
                a2 = ((1.0 - alpha) / a0).toFloat(),
            )
        }

        /**
         * AULowpass/AUHighpass expose resonance 0..1; 0 is a Butterworth response (Q 0.707) and 1 is
         * a hard peak (Q 10). This mapping is an approximation - the native coefficient formula was
         * not recovered.
         */
        private fun qOf(resonance: Double): Double = 0.7071 + resonance.coerceIn(0.0, 1.0) * 9.3
    }
}

/** One channel of transposed direct-form-II biquad state. */
internal class AutoMixBiquadState {
    private var z1: Float = 0f
    private var z2: Float = 0f

    fun process(input: Float, coefficients: AutoMixBiquadCoefficients): Float {
        val y = coefficients.b0 * input + z1
        z1 = coefficients.b1 * input - coefficients.a1 * y + z2
        z2 = coefficients.b2 * input - coefficients.a2 * y
        return y
    }

    fun reset() {
        z1 = 0f
        z2 = 0f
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
        remixFilterAActive = settings.remixFilterAHz > 0f && settings.remixFilterAHz < sampleRate * 0.45f
        remixFilterBActive = settings.remixFilterBHz > 0f && settings.remixFilterBHz < sampleRate * 0.45f
        bypassed = !lowPassActive && !highPassActive && !remixFilterAActive && !remixFilterBActive

        lowPass = if (lowPassActive) {
            AutoMixBiquadCoefficients.lowPass(settings.lowPassHz.toDouble(), settings.lowPassResonance.toDouble(), sampleRate)
        } else {
            AutoMixBiquadCoefficients.PASSTHROUGH
        }
        highPass = if (highPassActive) {
            AutoMixBiquadCoefficients.highPass(settings.highPassHz.toDouble(), 0.0, sampleRate)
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

    private fun remixCoefficients(hertz: Float, highPass: Boolean, resonance: Float): AutoMixBiquadCoefficients {
        if (hertz <= 0f) return AutoMixBiquadCoefficients.PASSTHROUGH
        return if (highPass) {
            AutoMixBiquadCoefficients.highPass(hertz.toDouble(), resonance.toDouble(), sampleRate)
        } else {
            AutoMixBiquadCoefficients.lowPass(hertz.toDouble(), resonance.toDouble(), sampleRate)
        }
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

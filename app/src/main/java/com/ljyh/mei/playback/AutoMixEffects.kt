package com.ljyh.mei.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The AutoMix send/delay chain of one deck, in DSPGraph terms:
 *   input -> send (send_mixer_gain) -> delay (dry/wet, time, feedback, LP) -> wet (fx_mixer_wet)
 *   input -> dry (fx_mixer_dry)
 * Defaults are the DSPGraph ones: dry 1, wet 0 (the wet path is muted until a style opens it).
 */
data class AutoMixEffectSettings(
    val dryGain: Float = 1f,
    val wetGain: Float = 0f,
    val sendGain: Float = 1f,
    val delayDryWet: Float = 1f,
    val delaySeconds: Float = 0.3f,
    val delayFeedback: Float = 0.35f,
    val delayLowPassHz: Float = 2500f,
    /** REMIX_FX reverb, applied in line: send into the reverb, mixed with dry by the dry/wet pair. */
    val reverbOn: Boolean = false,
    val reverbSend: Float = 0f,
    val reverbDry: Float = 1f,
    val reverbWet: Float = 0f,
    val reverbSeconds: Float = 2f,
    /** REMIX_FX flanger: LFO Hz, depth/center/mix 0..1, feedback 0..1. */
    val flangerOn: Boolean = false,
    val flangerRate: Float = 2f,
    val flangerDepth: Float = 0.3f,
    val flangerFeedback: Float = 0.5f,
    val flangerCenter: Float = 0.5f,
    val flangerMix: Float = 0f,
    /** REMIX_FX gater: cycles per second and depth 0..1. */
    val gaterOn: Boolean = false,
    val gaterRateHz: Float = 7f,
    val gaterDepth: Float = 0f,
    /** REMIX_FX repeater: loop = one beat / rate; mix blends the loop with the live signal. */
    val repeaterOn: Boolean = false,
    val repeaterRate: Float = 2f,
    val repeaterMix: Float = 0f,
    val beatsPerMinute: Float = 120f,
    /** AUX_REVERB in the wet branch (after the delay): dry/wet 0..1 and decay seconds. */
    val auxReverbDryWet: Float = 0f,
    val auxReverbSeconds: Float = 2f,
)

/** Live effect settings of one deck: the transition loop writes, the audio thread reads. */
class AutoMixEffectState {
    @Volatile var dryGain: Float = 1f
    @Volatile var wetGain: Float = 0f
    @Volatile var sendGain: Float = 1f
    @Volatile var delayDryWet: Float = 1f
    @Volatile var delaySeconds: Float = 0.3f
    @Volatile var delayFeedback: Float = 0.35f
    @Volatile var delayLowPassHz: Float = 2500f
    @Volatile var reverbOn: Boolean = false
    @Volatile var reverbSend: Float = 0f
    @Volatile var reverbDry: Float = 1f
    @Volatile var reverbWet: Float = 0f
    @Volatile var reverbSeconds: Float = 2f
    @Volatile var flangerOn: Boolean = false
    @Volatile var flangerRate: Float = 2f
    @Volatile var flangerDepth: Float = 0.3f
    @Volatile var flangerFeedback: Float = 0.5f
    @Volatile var flangerCenter: Float = 0.5f
    @Volatile var flangerMix: Float = 0f
    @Volatile var gaterOn: Boolean = false
    @Volatile var gaterRateHz: Float = 7f
    @Volatile var gaterDepth: Float = 0f
    @Volatile var repeaterOn: Boolean = false
    @Volatile var repeaterRate: Float = 2f
    @Volatile var repeaterMix: Float = 0f
    @Volatile var beatsPerMinute: Float = 120f
    @Volatile var auxReverbDryWet: Float = 0f
    @Volatile var auxReverbSeconds: Float = 2f

    fun apply(settings: AutoMixEffectSettings) {
        dryGain = settings.dryGain
        wetGain = settings.wetGain
        sendGain = settings.sendGain
        delayDryWet = settings.delayDryWet
        delaySeconds = settings.delaySeconds
        delayFeedback = settings.delayFeedback
        delayLowPassHz = settings.delayLowPassHz
        reverbOn = settings.reverbOn
        reverbSend = settings.reverbSend
        reverbDry = settings.reverbDry
        reverbWet = settings.reverbWet
        reverbSeconds = settings.reverbSeconds
        flangerOn = settings.flangerOn
        flangerRate = settings.flangerRate
        flangerDepth = settings.flangerDepth
        flangerFeedback = settings.flangerFeedback
        flangerCenter = settings.flangerCenter
        flangerMix = settings.flangerMix
        gaterOn = settings.gaterOn
        gaterRateHz = settings.gaterRateHz
        gaterDepth = settings.gaterDepth
        repeaterOn = settings.repeaterOn
        repeaterRate = settings.repeaterRate
        repeaterMix = settings.repeaterMix
        beatsPerMinute = settings.beatsPerMinute
        auxReverbDryWet = settings.auxReverbDryWet
        auxReverbSeconds = settings.auxReverbSeconds
    }

    fun reset() = apply(AutoMixEffectSettings())

    fun snapshot(): AutoMixEffectSettings = AutoMixEffectSettings(
        dryGain = dryGain,
        wetGain = wetGain,
        sendGain = sendGain,
        delayDryWet = delayDryWet,
        delaySeconds = delaySeconds,
        delayFeedback = delayFeedback,
        delayLowPassHz = delayLowPassHz,
        reverbOn = reverbOn,
        reverbSend = reverbSend,
        reverbDry = reverbDry,
        reverbWet = reverbWet,
        reverbSeconds = reverbSeconds,
        flangerOn = flangerOn,
        flangerRate = flangerRate,
        flangerDepth = flangerDepth,
        flangerFeedback = flangerFeedback,
        flangerCenter = flangerCenter,
        flangerMix = flangerMix,
        gaterOn = gaterOn,
        gaterRateHz = gaterRateHz,
        gaterDepth = gaterDepth,
        repeaterOn = repeaterOn,
        repeaterRate = repeaterRate,
        repeaterMix = repeaterMix,
        beatsPerMinute = beatsPerMinute,
        auxReverbDryWet = auxReverbDryWet,
        auxReverbSeconds = auxReverbSeconds,
    )
}

/**
 * The pure DSP of the send/delay chain: one delay line per channel with feedback and a one-pole
 * low-pass in the loop, plus the dry/wet mix. Kept separate from the Media3 processor so the
 * arithmetic can be exercised in plain JVM tests.
 */
internal class AutoMixEffectDsp {
    private var sampleRate = 0
    private var channelCount = 0
    private var maxDelaySamples = 0
    private var delaySamples = 0
    private var lowPassCoefficient = 1f
    private var writeCursor = 0
    private var buffer = FloatArray(0)
    private var lowPassState = FloatArray(0)
    private var bypassed = true
    private var reverbActive = false
    private var flangerActive = false
    private var flangerPhase = 0f
    private var settings = AutoMixEffectSettings()
    private val reverb = AutoMixReverbDsp()
    private val flanger = AutoMixFlangerDsp()
    private val gater = AutoMixGaterDsp()
    private val repeater = AutoMixRepeaterDsp()
    private var auxReverbActive = false
    private val auxReverb = AutoMixReverbDsp()

    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        maxDelaySamples = max(2, (sampleRate * MAX_DELAY_SECONDS).roundToInt())
        buffer = FloatArray(channelCount * maxDelaySamples)
        lowPassState = FloatArray(channelCount)
        writeCursor = 0
        reverb.configure(sampleRate, channelCount)
        flanger.configure(sampleRate, channelCount)
        flangerPhase = 0f
        gater.flush()
        repeater.configure(sampleRate, channelCount)
        auxReverb.configure(sampleRate, channelCount)
        apply(settings)
    }

    fun apply(newSettings: AutoMixEffectSettings) {
        settings = newSettings
        if (sampleRate <= 0) return
        delaySamples = (newSettings.delaySeconds.coerceIn(MIN_DELAY_SECONDS, MAX_DELAY_SECONDS) * sampleRate)
            .roundToInt().coerceIn(1, maxDelaySamples - 1)
        val cutoff = newSettings.delayLowPassHz.coerceIn(20f, sampleRate * 0.45f)
        lowPassCoefficient = (1.0 - exp(-2.0 * PI * cutoff / sampleRate)).toFloat()
        bypassed = newSettings.wetGain < BYPASS_EPSILON
        reverbActive = newSettings.reverbOn && newSettings.reverbSend > BYPASS_EPSILON &&
            newSettings.reverbWet > BYPASS_EPSILON
        reverb.apply(newSettings.reverbSeconds)
        flangerActive = newSettings.flangerOn && newSettings.flangerMix > BYPASS_EPSILON
        flanger.apply(
            rateHz = newSettings.flangerRate,
            depth = newSettings.flangerDepth,
            feedback = newSettings.flangerFeedback,
            center = newSettings.flangerCenter,
            mix = newSettings.flangerMix,
            on = flangerActive,
        )
        gater.apply(newSettings.gaterRateHz, newSettings.gaterDepth, newSettings.gaterOn)
        repeater.apply(
            bpm = newSettings.beatsPerMinute,
            rate = newSettings.repeaterRate,
            mix = newSettings.repeaterMix,
            on = newSettings.repeaterOn,
        )
        auxReverbActive = newSettings.wetGain > BYPASS_EPSILON && newSettings.auxReverbDryWet > BYPASS_EPSILON
        auxReverb.apply(newSettings.auxReverbSeconds)
    }

    fun flush() {
        buffer.fill(0f)
        lowPassState.fill(0f)
        writeCursor = 0
        reverb.flush()
        flanger.flush()
        flangerPhase = 0f
        gater.flush()
        repeater.flush()
        auxReverb.flush()
    }

    fun process(input: Float, channel: Int): Float {
        val active = settings
        var value = input
        if (flangerActive) {
            value = flanger.process(value, channel, flangerPhase)
            if (channel == channelCount - 1) flangerPhase = flanger.advance(flangerPhase)
        }
        value = gater.process(value, channel, sampleRate, channel == channelCount - 1)
        value = repeater.process(value, channel)
        if (reverbActive) {
            value = value * active.reverbDry + reverb.process(value * active.reverbSend, channel) * active.reverbWet
        }
        val dry = value * active.dryGain
        if (bypassed || channelCount <= 0) return dry
        val base = channel * maxDelaySamples
        var readIndex = writeCursor - delaySamples
        if (readIndex < 0) readIndex += maxDelaySamples
        val delayed = buffer[base + readIndex]
        val filtered = lowPassState[channel] + lowPassCoefficient * (delayed - lowPassState[channel])
        lowPassState[channel] = filtered
        buffer[base + writeCursor] = value * active.sendGain + filtered * active.delayFeedback
        val send = value * active.sendGain
        val delayedMix = send * (1f - active.delayDryWet) + filtered * active.delayDryWet
        val wetSignal = if (auxReverbActive) {
            delayedMix * (1f - active.auxReverbDryWet) + auxReverb.process(delayedMix, channel) * active.auxReverbDryWet
        } else {
            delayedMix
        }
        if (channel == channelCount - 1) {
            writeCursor += 1
            if (writeCursor >= maxDelaySamples) writeCursor = 0
        }
        return dry + wetSignal * active.wetGain
    }

    companion object {
        const val MAX_DELAY_SECONDS: Float = 2f
        const val MIN_DELAY_SECONDS: Float = 0.005f
        const val BYPASS_EPSILON: Float = 0.0001f
    }
}

/**
 * The AutoMix AUX_DELAY / send chain as a per-deck audio processor, inserted after
 * [AutoMixFilterProcessor]. It is bit-transparent while no style opens the wet path
 * (fx_mixer_wet stays 0, as in the DSPGraph default), and resets its delay memory whenever a
 * transition ends (the controller resets the shared [AutoMixEffectState]).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AutoMixEffectProcessor(
    private val state: AutoMixEffectState,
) : BaseAudioProcessor() {
    private var sampleRate = 0
    private var channelCount = 0
    private var encoding = C.ENCODING_INVALID
    private var applied: AutoMixEffectSettings? = null
    private var channelCursor = 0
    private val dsp = AutoMixEffectDsp()

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding !in setOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding
        channelCursor = 0
        applied = null
        dsp.configure(sampleRate, channelCount)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return

        val output = replaceOutputBuffer(inputBuffer.remaining()).order(ByteOrder.nativeOrder())
        inputBuffer.order(ByteOrder.nativeOrder())
        refreshConfiguration()
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> while (inputBuffer.remaining() >= Float.SIZE_BYTES) {
                output.putFloat(process(inputBuffer.float))
            }
            C.ENCODING_PCM_16BIT -> while (inputBuffer.remaining() >= Short.SIZE_BYTES) {
                val sample = inputBuffer.short / Short.MAX_VALUE.toFloat()
                val rendered = (process(sample).coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()
                output.putShort(rendered)
            }
        }
        output.flip()
    }

    override fun onFlush() {
        channelCursor = 0
        dsp.flush()
    }

    override fun onReset() {
        sampleRate = 0
        channelCount = 0
        encoding = C.ENCODING_INVALID
        applied = null
        channelCursor = 0
        dsp.flush()
    }

    private fun refreshConfiguration() {
        val settings = state.snapshot()
        if (settings == applied) return
        applied = settings
        dsp.apply(settings)
    }

    private fun process(sample: Float): Float {
        val rendered = dsp.process(sample, channelCursor)
        channelCursor += 1
        if (channelCursor >= channelCount) channelCursor = 0
        return rendered
    }
}

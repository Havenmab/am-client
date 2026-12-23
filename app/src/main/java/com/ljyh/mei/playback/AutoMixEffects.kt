package com.ljyh.mei.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import com.ljyh.mei.playback.automix.AutoMixReverb2
import com.ljyh.mei.playback.automix.AutoMixSmartReverbDefaults
import com.ljyh.mei.playback.automix.AutoMixSmartReverbReturn
import com.ljyh.mei.playback.automix.AutoMixSmartReverbSample
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.ceil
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
    /** INPUT_GAIN player_gain: the lane input gain (Gain1, before AURemixFX). */
    val inputGain: Float = 1f,
    val dryGain: Float = 1f,
    val wetGain: Float = 0f,
    val sendGain: Float = 1f,
    // The defaults below are the 27.2.1 DSPGraph parameter defaults (DSPGraph.dspg):
    // DLdw 0, DLdt 1, DLfb 50, DLlf 2500, RXvw 1, RXvt 1, RXfr 1/RXfm 1/RXff 0/RXfd 0/RXfc 0,
    // RXgr 1/RXgd 1/RXgw 0.5/RXgg 0.5/RXgf 0.5, RXpr 1/RXpm 1, RVdw 0, RVlf 1. A style that turns
    // an effect on without automating one of its parameters keeps the graph's default, not zero.
    val delayDryWet: Float = 0f,
    val delaySeconds: Float = 1f,
    val delayFeedback: Float = 0.5f,
    val delayLowPassHz: Float = 2500f,
    /** REMIX_FX reverb, applied in line: send into the reverb, mixed with dry by the dry/wet pair. */
    val reverbOn: Boolean = false,
    val reverbSend: Float = 0f,
    val reverbDry: Float = 1f,
    val reverbWet: Float = 1f,
    val reverbSeconds: Float = 1f,
    /** REMIX_FX flanger: LFO Hz, depth/center/mix 0..1, feedback 0..1. */
    val flangerOn: Boolean = false,
    val flangerRate: Float = 1f,
    val flangerDepth: Float = 0f,
    val flangerFeedback: Float = 0f,
    val flangerCenter: Float = 0f,
    val flangerMix: Float = 1f,
    /** REMIX_FX gater: cycles per second and depth 0..1. */
    val gaterOn: Boolean = false,
    /** remixfx_gater_rate: an index into REMIX_LFO_BEATS (beat-synced period), not Hz. */
    val gaterRateHz: Float = 1f,
    val gaterDepth: Float = 1f,
    /** remixfx_gater_pw (0..1); the bridge does not sample it yet, so it keeps the native 0.5. */
    val gaterPulseWidth: Float = 0.5f,
    /** remixfx_gater_noise_level / _cutoff (0..1 each); the emitter gain is 10^(3*(level*cutoff-1)). */
    val gaterNoiseLevel: Float = 0f,
    val gaterNoiseCutoff: Float = 0f,
    /** REMIX_FX repeater: loop = one beat / rate; mix blends the loop with the live signal. */
    val repeaterOn: Boolean = false,
    val repeaterRate: Float = 1f,
    val repeaterMix: Float = 1f,
    val beatsPerMinute: Float = 120f,
    /**
     * REMIX_FX TapeDelay (remixfx_delay_*), after the flanger and before the remix reverb: on,
     * rate index into the 24-entry divisor table, feedback 0..0.90 and level 0..1.
     */
    val tapeDelayOn: Boolean = false,
    val tapeDelayRate: Float = 10f,
    val tapeDelayFeedback: Float = 0f,
    val tapeDelayLevel: Float = 0f,
    /**
     * AUX_REVERB in the wet branch (after the delay). The AUReverb2 parameters are the engine's
     * RV* graph parameters (AutomationEffectParameter table): RVdw dry/wet 0..1 (stored as a
     * percentage), RVlf/RVhf decay seconds, RVmi/RVma min/max delay seconds, RVrr randomization
     * 1..1000, RVga gain dB (default 1.0).
     */
    val auxReverbDryWet: Float = 0f,
    val auxReverbSeconds: Float = 1f,
    val auxReverbHighDecay: Float = 0.5f,
    val auxReverbMinDelay: Float = 0.008f,
    val auxReverbMaxDelay: Float = 0.05f,
    val auxReverbRandomize: Float = 1f,
    val auxReverbGainDb: Float = 1f,
    /** AUFilter peak EQ (Fcg1/Fcf1/Fbw1): centre Hz, gain dB and bandwidth octaves. */
    val peakEqHz: Float = 2500f,
    val peakEqGainDb: Float = 0f,
    val peakEqBandwidthOctaves: Float = 2f,
    /** remixfx_lfo_phase_sync: on the rising edge the gater and flanger LFO phases restart. */
    val lfoPhaseSync: Boolean = false,
)

/** Live effect settings of one deck: the transition loop writes, the audio thread reads. */
class AutoMixEffectState {
    @Volatile var inputGain: Float = 1f
    @Volatile var dryGain: Float = 1f
    @Volatile var wetGain: Float = 0f
    @Volatile var sendGain: Float = 1f
    @Volatile var delayDryWet: Float = 0f
    @Volatile var delaySeconds: Float = 1f
    @Volatile var delayFeedback: Float = 0.5f
    @Volatile var delayLowPassHz: Float = 2500f
    @Volatile var reverbOn: Boolean = false
    @Volatile var reverbSend: Float = 0f
    @Volatile var reverbDry: Float = 1f
    @Volatile var reverbWet: Float = 1f
    @Volatile var reverbSeconds: Float = 1f
    @Volatile var flangerOn: Boolean = false
    @Volatile var flangerRate: Float = 1f
    @Volatile var flangerDepth: Float = 0f
    @Volatile var flangerFeedback: Float = 0f
    @Volatile var flangerCenter: Float = 0f
    @Volatile var flangerMix: Float = 1f
    @Volatile var gaterOn: Boolean = false
    @Volatile var gaterRateHz: Float = 1f
    @Volatile var gaterDepth: Float = 1f
    @Volatile var gaterPulseWidth: Float = 0.5f
    @Volatile var gaterNoiseLevel: Float = 0f
    @Volatile var gaterNoiseCutoff: Float = 0f
    @Volatile var repeaterOn: Boolean = false
    @Volatile var repeaterRate: Float = 1f
    @Volatile var repeaterMix: Float = 1f
    @Volatile var beatsPerMinute: Float = 120f
    @Volatile var tapeDelayOn: Boolean = false
    @Volatile var tapeDelayRate: Float = 10f
    @Volatile var tapeDelayFeedback: Float = 0f
    @Volatile var tapeDelayLevel: Float = 0f
    @Volatile var auxReverbDryWet: Float = 0f
    @Volatile var auxReverbSeconds: Float = 1f
    @Volatile var auxReverbHighDecay: Float = 0.5f
    @Volatile var auxReverbMinDelay: Float = 0.008f
    @Volatile var auxReverbMaxDelay: Float = 0.05f
    @Volatile var auxReverbRandomize: Float = 1f
    @Volatile var auxReverbGainDb: Float = 1f
    @Volatile var peakEqHz: Float = 2500f
    @Volatile var peakEqGainDb: Float = 0f
    @Volatile var peakEqBandwidthOctaves: Float = 2f
    @Volatile var lfoPhaseSync: Boolean = false

    /**
     * Content position (microseconds) of the PCM the deck's [AutoMixEffectProcessor] has just
     * processed: the write cursor, not the audible playhead. The AudioTrack buffer on this device
     * is 1.6 s, so the style's filters/effects are heard 1.6 s after they are written; the
     * controller samples them at this position to keep them aligned with the audible gain envelope.
     */
    @Volatile private var writtenContentUs: Long = C.TIME_UNSET

    /**
     * Song-time tempo schedule for the pitch processor on this deck (target RateSchedule +
     * 0.5 s steps). The controller publishes it at transition begin and updates the fallback rate
     * every 20 ms; clearing it returns the deck to the plain PlaybackParameters speed.
     */
    @Volatile var pitchRateLane: AutoMixRateLane? = null
    @Volatile var pitchFallbackRate: Float = 1f

    fun publishPitchPlan(lane: AutoMixRateLane?, fallbackRate: Float) {
        pitchRateLane = lane
        pitchFallbackRate = fallbackRate
    }

    fun updatePitchFallback(rate: Float) {
        pitchFallbackRate = rate
    }

    fun clearPitchPlan() {
        pitchRateLane = null
        pitchFallbackRate = 1f
    }

    fun publishWrittenContent(contentUs: Long) {
        writtenContentUs = contentUs
    }

    /** Write-cursor content position in ms; [Long.MIN_VALUE] while the processor has not flushed. */
    fun writtenContentMs(): Long =
        if (writtenContentUs == C.TIME_UNSET) Long.MIN_VALUE else writtenContentUs / 1_000L

    fun apply(settings: AutoMixEffectSettings) {
        inputGain = settings.inputGain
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
        gaterPulseWidth = settings.gaterPulseWidth
        gaterNoiseLevel = settings.gaterNoiseLevel
        gaterNoiseCutoff = settings.gaterNoiseCutoff
        repeaterOn = settings.repeaterOn
        repeaterRate = settings.repeaterRate
        repeaterMix = settings.repeaterMix
        beatsPerMinute = settings.beatsPerMinute
        tapeDelayOn = settings.tapeDelayOn
        tapeDelayRate = settings.tapeDelayRate
        tapeDelayFeedback = settings.tapeDelayFeedback
        tapeDelayLevel = settings.tapeDelayLevel
        auxReverbDryWet = settings.auxReverbDryWet
        auxReverbSeconds = settings.auxReverbSeconds
        auxReverbHighDecay = settings.auxReverbHighDecay
        auxReverbMinDelay = settings.auxReverbMinDelay
        auxReverbMaxDelay = settings.auxReverbMaxDelay
        auxReverbRandomize = settings.auxReverbRandomize
        auxReverbGainDb = settings.auxReverbGainDb
        peakEqHz = settings.peakEqHz
        peakEqGainDb = settings.peakEqGainDb
        peakEqBandwidthOctaves = settings.peakEqBandwidthOctaves
        lfoPhaseSync = settings.lfoPhaseSync
    }

    fun reset() = apply(AutoMixEffectSettings())

    fun snapshot(): AutoMixEffectSettings = AutoMixEffectSettings(
        inputGain = inputGain,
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
        gaterPulseWidth = gaterPulseWidth,
        gaterNoiseLevel = gaterNoiseLevel,
        gaterNoiseCutoff = gaterNoiseCutoff,
        repeaterOn = repeaterOn,
        repeaterRate = repeaterRate,
        repeaterMix = repeaterMix,
        beatsPerMinute = beatsPerMinute,
        tapeDelayOn = tapeDelayOn,
        tapeDelayRate = tapeDelayRate,
        tapeDelayFeedback = tapeDelayFeedback,
        tapeDelayLevel = tapeDelayLevel,
        auxReverbDryWet = auxReverbDryWet,
        auxReverbSeconds = auxReverbSeconds,
        auxReverbHighDecay = auxReverbHighDecay,
        auxReverbMinDelay = auxReverbMinDelay,
        auxReverbMaxDelay = auxReverbMaxDelay,
        auxReverbRandomize = auxReverbRandomize,
        auxReverbGainDb = auxReverbGainDb,
        peakEqHz = peakEqHz,
        peakEqGainDb = peakEqGainDb,
        peakEqBandwidthOctaves = peakEqBandwidthOctaves,
        lfoPhaseSync = lfoPhaseSync,
    )
}

/**
 * The pure DSP of the AutoMix chain, in the TahoeDsp27.processSubBlock order. Per frame:
 *   Gain1 (player_gain)
 *   -> AURemixFX: repeater -> Filter A -> Filter B -> gater -> flanger -> remix TapeDelay
 *      -> remix reverb (AUReverb2, stereo-coupled, inline dry/wet)
 *   -> AUFilter peak EQ (Fcg1/Fcf1/Fbw1) -> main lane filters: AUHP1 -> AULP1
 *   -> dry (fx_mixer_dry)
 *   -> send (send_mixer_gain) -> delay (dry/wet, time, feedback, one-pole LP)
 *      -> AUX_REVERB (AUReverb2) -> wet (fx_mixer_wet)
 *
 * The lane and remix filters come from [AutoMixFilterDsp] so the remix pair sits after the
 * repeater and the main pair after the whole remix section, as in the native graph. The remix
 * TapeDelay (TahoeDsp27 L472-485: 24-entry divisor table, 8 kHz one-pole damping, sqrt(2) wet)
 * and the peak EQ (TahoeDsp27 L239-244/L494-498) are implemented at their native nodes; no
 * reachable 27.2.1 style currently opens either (no remixfx_delay_* / FILTER parameters in the
 * 24-style catalog), so the current output is unchanged.
 *
 * The reverbs are the Apple AUReverb2 port ([AutoMixReverb2]) instead of the earlier in-house
 * Schroeder reverb ([AutoMixReverbDsp] stays in AutoMixReverb.kt for comparison). AUReverb2
 * couples the stereo pair (it excites all 16 rings from the average of both channels), so the
 * deck path drives this class frame-wise through [processFrame]; [process] is the single-channel
 * streaming entry the mono unit tests use.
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
    // REMIX_FX TapeDelay (TahoeDsp27 L472-485): allocated lazily the first time a style opens it.
    private var maxTapeDelaySamples = 0
    private var tapeDelaySamples = 0
    private var tapeDelayLowPassCoefficient = 1f
    private var tapeDelayWriteCursor = 0
    private var tapeDelayBuffer = FloatArray(0)
    private var tapeDelayLowPassState = FloatArray(0)
    private var tapeDelayActive = false
    private var tapeDelayFeedback = 0f
    private var tapeDelayGain = 0f
    private var bypassed = true
    private var reverbActive = false
    private var flangerActive = false
    private var flangerPhase = 0f
    private var settings = AutoMixEffectSettings()
    private val flanger = AutoMixFlangerDsp()
    private val gater = AutoMixGaterDsp()
    private val repeater = AutoMixRepeaterDsp()
    private val filters = AutoMixFilterDsp()
    // AUFilter peak EQ (TahoeDsp27 L239-244/L494-498), applied before the main HP/LP.
    private var peakEqActive = false
    private var peakEq = AutoMixBiquadCoefficients.PASSTHROUGH
    private var peakEqState = arrayOf<AutoMixBiquadState>()
    private var auxReverbActive = false
    private var reverb2: AutoMixReverb2? = null
    private var auxStage: AutoMixSmartReverbReturn? = null
    private var auxSample: AutoMixSmartReverbSample? = null
    private var reverbPrepared = false
    private var reverbSecondsApplied = Float.NaN
    private var lfoSyncPositive = false

    private var frameValues = FloatArray(2)
    private var frameDelayedMix = FloatArray(2)
    private var frameDry = FloatArray(2)
    private val reverbOutputs = FloatArray(2)
    private val reverbScratch = FloatArray(16)
    private val auxReverbOutputs = FloatArray(2)
    private val monoInput = FloatArray(1)
    private val monoOutput = FloatArray(1)

    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        maxDelaySamples = max(2, (sampleRate * MAX_DELAY_SECONDS).roundToInt())
        buffer = FloatArray(channelCount * maxDelaySamples)
        lowPassState = FloatArray(channelCount)
        writeCursor = 0
        maxTapeDelaySamples = max(2, ceil(sampleRate * 240.0 / MIN_REMIX_BPM).toInt() + 1)
        tapeDelayBuffer = FloatArray(0)
        tapeDelayLowPassState = FloatArray(channelCount)
        tapeDelayWriteCursor = 0
        tapeDelaySamples = 0
        tapeDelayActive = false
        tapeDelayFeedback = 0f
        tapeDelayGain = 0f
        tapeDelayLowPassCoefficient =
            (1.0 - exp(-2.0 * PI * min(8000.0, sampleRate * 0.45) / sampleRate)).toFloat()
        val frameSize = max(channelCount, 2)
        frameValues = FloatArray(frameSize)
        frameDelayedMix = FloatArray(frameSize)
        frameDry = FloatArray(frameSize)
        flanger.configure(sampleRate, channelCount)
        flangerPhase = 0f
        gater.flush()
        repeater.configure(sampleRate, channelCount)
        filters.configure(sampleRate, channelCount)
        peakEq = AutoMixBiquadCoefficients.PASSTHROUGH
        peakEqActive = false
        peakEqState = Array(channelCount) { AutoMixBiquadState() }
        reverb2 = AutoMixReverb2(sampleRate.toDouble())
        auxStage = AutoMixSmartReverbReturn(sampleRate.toDouble())
        auxSample = null
        reverbPrepared = false
        reverbSecondsApplied = Float.NaN
        lfoSyncPositive = false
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
        if (reverbActive) ensureReverb(newSettings.reverbSeconds)
        flangerActive = newSettings.flangerOn && newSettings.flangerMix > BYPASS_EPSILON
        // The rate fields are the AURemixFX LFO/repeater table indices (TahoeDsp27 LFO_BEATS /
        // REPEATER_BEATS), so the modulation periods follow remixfx_beats_per_minute.
        flanger.apply(
            rateIndex = newSettings.flangerRate,
            depth = newSettings.flangerDepth,
            feedback = newSettings.flangerFeedback,
            center = newSettings.flangerCenter,
            mix = newSettings.flangerMix,
            beatsPerMinute = newSettings.beatsPerMinute,
            sampleRate = sampleRate,
            on = flangerActive,
        )
        gater.apply(
            rateIndex = newSettings.gaterRateHz,
            depth = newSettings.gaterDepth,
            pulseWidth = newSettings.gaterPulseWidth,
            noiseLevel = newSettings.gaterNoiseLevel,
            noiseCutoff = newSettings.gaterNoiseCutoff,
            beatsPerMinute = newSettings.beatsPerMinute,
            sampleRate = sampleRate,
            on = newSettings.gaterOn,
        )
        repeater.apply(
            bpm = newSettings.beatsPerMinute,
            rate = newSettings.repeaterRate,
            mix = newSettings.repeaterMix,
            on = newSettings.repeaterOn,
        )
        // REMIX_FX TapeDelay: tapeDelayBeats(rate) = 4 / TAPE_DELAY_DIVISORS[rate], converted to
        // samples with the native remix bpm clamp (30..260), TahoeDsp27 L323/L333/L372.
        val tapeBpm = if (newSettings.beatsPerMinute.isFinite()) {
            newSettings.beatsPerMinute.toDouble().coerceIn(MIN_REMIX_BPM, MAX_REMIX_BPM)
        } else {
            MIN_REMIX_BPM
        }
        val tapeRateIndex = newSettings.tapeDelayRate.roundToInt().coerceIn(0, TAPE_DELAY_DIVISORS.size - 1)
        val tapeBeats = 4.0 / TAPE_DELAY_DIVISORS[tapeRateIndex]
        val tapeBeatFrames = 60.0 * sampleRate / tapeBpm
        tapeDelaySamples = (tapeBeats * tapeBeatFrames).roundToInt().coerceIn(1, maxTapeDelaySamples - 1)
        tapeDelayActive = newSettings.tapeDelayOn && newSettings.tapeDelayLevel > TAPE_DELAY_LEVEL_EPSILON
        tapeDelayFeedback = newSettings.tapeDelayFeedback.coerceIn(0f, TAPE_DELAY_MAX_FEEDBACK)
        tapeDelayGain = newSettings.tapeDelayLevel.coerceIn(0f, 1f) * TAPE_DELAY_WET_SCALE
        if (tapeDelayActive && tapeDelayBuffer.size != channelCount * maxTapeDelaySamples) {
            tapeDelayBuffer = FloatArray(channelCount * maxTapeDelaySamples)
            tapeDelayLowPassState.fill(0f)
            tapeDelayWriteCursor = 0
        }
        // AUFilter peak EQ (Fcg1 dB / Fcf1 Hz / Fbw1 octaves); 0 dB is the native identity.
        peakEq = if (newSettings.peakEqGainDb != 0f) {
            AutoMixBiquadCoefficients.peak(
                cutoffHz = newSettings.peakEqHz.toDouble(),
                gainDb = newSettings.peakEqGainDb.toDouble(),
                bandwidthOctaves = newSettings.peakEqBandwidthOctaves.toDouble(),
                sampleRate = sampleRate,
            )
        } else {
            AutoMixBiquadCoefficients.PASSTHROUGH
        }
        peakEqActive = peakEq != AutoMixBiquadCoefficients.PASSTHROUGH
        auxReverbActive = newSettings.wetGain > BYPASS_EPSILON && newSettings.auxReverbDryWet > BYPASS_EPSILON
        auxSample = if (auxReverbActive) buildAuxSample(newSettings) else null
    }

    /**
     * Applies the lane filter settings inside the effect chain: remix Filter A/B after the
     * repeater and the main LP/HP after the remix section, at the native nodes. Defaults bypass
     * all four filters.
     */
    fun applyFilters(newSettings: AutoMixFilterSettings) {
        filters.apply(newSettings)
    }

    /**
     * Prepares the REMIX_FX reverb on first use and re-derives its decay when the style's
     * reverb time changes (the C generation-change path keeps the ring history).
     *
     * The real remix reverb is not AUReverb2: CLiveRemixerFX_FreezeReverb (SonicAudioUnits)
     * runs CPlatinumVerb (5-tap early reflections + 7 feedback combs + 4 allpasses + tone
     * filters), and its decay is one scalar T60 = 0.99 * RXvt seconds with NO frequency-dependent
     * damping (comb feedback g = 10^(-3*delay/(Fs*time*0.99))). AUReverb2's low/high decay pair
     * is therefore set equal (damping = 0) and scaled by 0.99 so the tail length matches RXvt;
     * the structure (early reflections, comb density, tone) is still an approximation.
     */
    private fun ensureReverb(seconds: Float) {
        val reverb = reverb2 ?: AutoMixReverb2(sampleRate.toDouble()).also { reverb2 = it }
        val low = REMIX_REVERB_T60_SCALE * seconds.coerceAtLeast(MIN_REVERB_SECONDS)
        if (!reverbPrepared) {
            reverb.initialize(
                minimumDelay = REVERB_MIN_DELAY_SECONDS,
                maximumDelay = REVERB_MAX_DELAY_SECONDS,
                seed = REVERB_SEED,
                lowDecay = low,
                highDecay = low,
                wetPercent = 100f,
                gainDb = 0f,
            )
            reverbPrepared = true
            reverbSecondsApplied = seconds
        } else if (seconds != reverbSecondsApplied) {
            reverb.update(low, low, 100f, 0f)
            reverbSecondsApplied = seconds
        }
    }

    /**
     * The AUX_REVERB branch runs through [AutoMixSmartReverbReturn] (AUReverb2 with its own
     * wet_percent / gain_db, then the wet recovery, HP2 10 Hz, LP2 22 kHz, Gain4 = the caller's
     * wetGain and the separate dry delay path). fx_reverb_dry_wet (0..1) feeds AUReverb2's
     * wet_percent; the C's return stage recovers the wet-only signal before adding the dry back,
     * so any value > 0 yields the full filtered wet return and 0 switches the reverb off
     * (return_process_sample). The sample is rebuilt in [apply] only when the settings change,
     * so the render path allocates nothing.
     */
    private fun buildAuxSample(settings: AutoMixEffectSettings): AutoMixSmartReverbSample {
        val low = settings.auxReverbSeconds.coerceIn(0.001f, 20f)
        // The engine's RV* parameters (AutomationEffectParameter): RVlf/RVhf are separate decay
        // times (not a fixed 1:0.5 ratio - styles 11/13/14/33/44 automate both, e.g. 6 s : 5 s),
        // RVmi/RVma size the 16 delay rings (0.008..0.9 s in style 33), RVrr (333 in styles
        // 11/33) seeds the reflection jitter, RVga is the gain in dB (default 1.0, not 0).
        val minimumDelay = settings.auxReverbMinDelay.coerceIn(0.0001f, 1f)
        val maximumDelay = maxOf(settings.auxReverbMaxDelay.coerceIn(0.0001f, 1f), minimumDelay + 0.001f)
        return AutoMixSmartReverbSample(
            reverb = AutoMixSmartReverbDefaults(
                wetPercent = (settings.auxReverbDryWet * 100f).coerceIn(0f, 100f),
                gainDb = settings.auxReverbGainDb.coerceIn(-20f, 20f),
                minimumDelay = minimumDelay,
                maximumDelay = maximumDelay,
                lowDecay = low,
                highDecay = settings.auxReverbHighDecay.coerceIn(0.001f, 20f),
                seed = settings.auxReverbRandomize.coerceIn(1f, 1000f),
            ),
            sendGain = 1f,
            returnGain = 1f,
        )
    }

    fun flush() {
        buffer.fill(0f)
        lowPassState.fill(0f)
        writeCursor = 0
        flanger.flush()
        flangerPhase = 0f
        gater.flush()
        repeater.flush()
        filters.flush()
        tapeDelayBuffer.fill(0f)
        tapeDelayLowPassState.fill(0f)
        tapeDelayWriteCursor = 0
        peakEqState.forEach { it.reset() }
        if (reverbPrepared) reverb2?.reset()
        auxStage?.reset()
        lfoSyncPositive = false
    }

    /**
     * Processes one frame of [channelCount] interleaved samples: inputs -> outputs. Outputs may
     * alias inputs. AUReverb2 needs both channels of a frame, so the deck path uses this instead
     * of the per-channel entry point.
     */
    fun processFrame(inputs: FloatArray, outputs: FloatArray) {
        val channels = channelCount
        if (channels <= 0 || sampleRate <= 0) {
            for (channel in 0 until channels) outputs[channel] = inputs[channel]
            return
        }
        val active = settings
        // remixfx_lfo_phase_sync (TahoeDsp27.processSubBlock): on the 0 -> 1 edge the gater and
        // flanger LFO phases restart from zero so both lock to the song clock.
        val syncPositive = active.lfoPhaseSync
        if (syncPositive && !lfoSyncPositive) {
            gater.resetPhase()
            flanger.resetPhase()
            flangerPhase = 0f
        }
        lfoSyncPositive = syncPositive
        // 1. channel-local AURemixFX in the native order (TahoeDsp27.processSubBlock L395-470):
        //    Repeater -> Filter A -> Filter B -> Gater -> Flanger. The native repeater captures its
        //    loop ahead of the remix filters (pre-FX), so the filters act on the loop output too;
        //    Gain1 (player_gain) is the first stage of the lane graph.
        for (channel in 0 until channels) {
            var value = inputs[channel] * active.inputGain
            value = repeater.process(value, channel)
            value = filters.processRemix(value, channel)
            value = gater.process(value, channel, sampleRate, channel == channels - 1)
            if (flangerActive) value = flanger.process(value, channel, flangerPhase)
            frameValues[channel] = value
        }
        if (flangerActive) {
            flanger.advanceWrite()
            flangerPhase = flanger.advance(flangerPhase)
        }
        // 1b. REMIX_FX TapeDelay (TahoeDsp27 L471-485): after the flanger and before the reverb.
        //     The feedback path is one-pole low-passed at 8 kHz; the wet is the raw delay tap *
        //     level * sqrt(2); the read tap and the feedback write are clamped to [-4, 4].
        if (tapeDelayActive) {
            for (channel in 0 until channels) {
                val base = channel * maxTapeDelaySamples
                var readIndex = tapeDelayWriteCursor - tapeDelaySamples
                if (readIndex < 0) readIndex += maxTapeDelaySamples
                val delayed = tapeDelayBuffer[base + readIndex]
                val lowPassed = tapeDelayLowPassState[channel] +
                    (delayed - tapeDelayLowPassState[channel]) * tapeDelayLowPassCoefficient
                tapeDelayLowPassState[channel] = lowPassed
                tapeDelayBuffer[base + tapeDelayWriteCursor] =
                    clampAudio(frameValues[channel] + lowPassed * tapeDelayFeedback)
                frameValues[channel] = clampAudio(frameValues[channel] + delayed * tapeDelayGain)
            }
            tapeDelayWriteCursor += 1
            if (tapeDelayWriteCursor >= maxTapeDelaySamples) tapeDelayWriteCursor = 0
        }
        // 2. REMIX_FX reverb (AUReverb2: 100% wet, mixed here by dry/wet). remixfx_reverb_send is
        //    the send into the reverb (TahoeDsp27 L487-490: rxReverb.processSample(l * rxRevSend,
        //    r * rxRevSend)) - it fades the tail in with remixfx_reverb_on, so omitting it made the
        //    reverb jump from silent to full input the moment the switch crossed 0.5 (style 20).
        if (reverbActive) {
            val reverb = reverb2
            if (reverb != null) {
                val send = active.reverbSend.coerceIn(0f, 1f)
                val leftValue = frameValues[0] * send
                val rightValue = (if (channels >= 2) frameValues[1] else frameValues[0]) * send
                reverb.renderFrame(leftValue, rightValue, reverbOutputs, reverbScratch)
                for (channel in 0 until channels) {
                    val wet = reverbOutputs[if (channel == 0) 0 else if (channel == 1) 1 else 0]
                    frameValues[channel] = frameValues[channel] * active.reverbDry + wet * active.reverbWet
                }
            } else {
                for (channel in 0 until channels) frameValues[channel] *= active.reverbDry
            }
        }
        // 2a. AUFilter peak EQ (Fcg1/Fcf1/Fbw1), ahead of the main HP/LP (TahoeDsp27 L495-498).
        if (peakEqActive) {
            for (channel in 0 until channels) {
                frameValues[channel] = peakEqState[channel].process(frameValues[channel], peakEq)
            }
        }
        // 2b. Main lane filters (AUHP1 -> AULP1) after the whole remix section, in front of the
        //     dry/send split (TahoeDsp27.processSubBlock L494-510).
        for (channel in 0 until channels) {
            frameValues[channel] = filters.processMain(frameValues[channel], channel)
        }
        // 3. dry, and the send/delay path when the wet path is open
        var anyWet = false
        for (channel in 0 until channels) {
            val value = frameValues[channel]
            val dry = value * active.dryGain
            frameDry[channel] = dry
            if (bypassed) continue
            anyWet = true
            val base = channel * maxDelaySamples
            var readIndex = writeCursor - delaySamples
            if (readIndex < 0) readIndex += maxDelaySamples
            val delayed = buffer[base + readIndex]
            val filtered = lowPassState[channel] + lowPassCoefficient * (delayed - lowPassState[channel])
            lowPassState[channel] = filtered
            val send = value * active.sendGain
            buffer[base + writeCursor] = send + filtered * active.delayFeedback
            frameDelayedMix[channel] = send * (1f - active.delayDryWet) + filtered * active.delayDryWet
        }
        if (!anyWet) {
            for (channel in 0 until channels) outputs[channel] = frameDry[channel]
            return
        }
        // 4. AUX_REVERB in the wet branch, then the wet gain
        if (auxReverbActive) {
            val stage = auxStage
            val sample = auxSample
            if (stage != null && sample != null) {
                val leftMix = frameDelayedMix[0]
                val rightMix = if (channels >= 2) frameDelayedMix[1] else frameDelayedMix[0]
                // SmartReverbReturn = AUReverb2 -> wet recovery -> HP2 -> LP2 -> Gain4 + dry delay.
                stage.processReturnFrame(sample, leftMix, rightMix, leftMix, rightMix, auxReverbOutputs)
                for (channel in 0 until channels) {
                    val mixed = auxReverbOutputs[if (channel == 0) 0 else if (channel == 1) 1 else 0]
                    outputs[channel] = frameDry[channel] + mixed * active.wetGain
                }
            } else {
                for (channel in 0 until channels) {
                    outputs[channel] = frameDry[channel] + frameDelayedMix[channel] * active.wetGain
                }
            }
        } else {
            for (channel in 0 until channels) {
                outputs[channel] = frameDry[channel] + frameDelayedMix[channel] * active.wetGain
            }
        }
        writeCursor += 1
        if (writeCursor >= maxDelaySamples) writeCursor = 0
    }

    /**
     * Single-channel streaming entry kept for the mono unit tests: AUReverb2 couples the stereo
     * pair, so a multi-channel instance must be driven through [processFrame].
     */
    fun process(input: Float, channel: Int): Float {
        check(channelCount == 1) {
            "AutoMixEffectDsp with " + channelCount + " channels must be driven with processFrame"
        }
        monoInput[0] = input
        processFrame(monoInput, monoOutput)
        return monoOutput[0]
    }

    /** TahoeDsp27.clampAudio: clamp to [-4, 4] and replace non-finite values with 0. */
    private fun clampAudio(value: Float): Float =
        if (!value.isFinite()) 0f else max(-4f, min(4f, value))

    companion object {
        const val MAX_DELAY_SECONDS: Float = 2f
        const val MIN_DELAY_SECONDS: Float = 0.005f
        const val BYPASS_EPSILON: Float = 0.0001f

        /** TahoeDsp27 MIN_REMIX_BPM / remixfx_beats_per_minute clamp (30..260). */
        private const val MIN_REMIX_BPM: Double = 30.0
        private const val MAX_REMIX_BPM: Double = 260.0
        private const val TAPE_DELAY_LEVEL_EPSILON: Float = 0.001f
        private const val TAPE_DELAY_MAX_FEEDBACK: Float = 0.90f
        private const val TAPE_DELAY_WET_SCALE: Float = 1.4142135f

        /** TahoeDsp27 TAPE_DELAY_DIVISORS: 2^octave * {1, 4/3, 3/2} for octave 0..7 (24 entries). */
        private val TAPE_DELAY_DIVISORS: DoubleArray = DoubleArray(24) { index ->
            val octave = index / 3
            val scale = (1 shl octave).toDouble()
            when (index % 3) {
                0 -> scale
                1 -> (4.0 / 3.0) * scale
                else -> 1.5 * scale
            }
        }

        /** AUReverb2 catalogue defaults (smart reverb sample): 0.008..0.05 s, seed 1. */
        private const val REVERB_MIN_DELAY_SECONDS: Float = 0.008f
        private const val REVERB_MAX_DELAY_SECONDS: Float = 0.05f
        private const val REVERB_SEED: Int = 1
        /**
         * REMIX_FX FreezeReverb / CPlatinumVerb: RT60 = 0.99 * RXvt with a single scalar decay
         * (CLiveRemixerFX_FreezeReverb::SetReverbParameter passes the time straight to
         * CPlatinumVerb::Coefficients; comb g = exp10(-3*delay/(Fs*time*0.99))).
         */
        private const val REMIX_REVERB_T60_SCALE: Float = 0.99f
        private const val MIN_REVERB_SECONDS: Float = 0.05f
    }
}

/**
 * The whole AutoMix DSP of one deck as a per-deck audio processor, inserted after
 * [TenBandEqualizerProcessor] and before the karaoke processor. It owns the lane filters too
 * ([AutoMixFilterProcessor] is no longer inserted in the chain), so the native circuit order holds
 * in one place:
 *   Gain1 (player_gain) -> repeater -> Filter A/B -> gater -> flanger -> remix TapeDelay
 *   -> remix reverb -> peak EQ -> main AUHP1/AULP1 -> dry/send -> delay -> aux reverb -> wet.
 * It is bit-transparent while no style opens the wet path and both filters are bypassed
 * (fx_mixer_wet stays 0, as in the DSPGraph default), and resets its memory whenever a
 * transition ends (the controller resets the shared [AutoMixEffectState] and
 * [AutoMixFilterState]).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AutoMixEffectProcessor(
    private val state: AutoMixEffectState,
    /** The same per-deck filter state the controller writes; null keeps all filters bypassed. */
    private val filterState: AutoMixFilterState? = null,
) : BaseAudioProcessor() {
    private var sampleRate = 0
    private var channelCount = 0
    private var encoding = C.ENCODING_INVALID
    private var applied: AutoMixEffectSettings? = null
    private var appliedFilters: AutoMixFilterSettings? = null
    private var frameInput = FloatArray(2)
    private var frameOutput = FloatArray(2)
    private val dsp = AutoMixEffectDsp()
    /** Content position of the stream started by the last flush (Media3 StreamMetadata). */
    private var streamContentOffsetUs: Long = C.TIME_UNSET
    private var processedFrames: Long = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding !in setOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding
        frameInput = FloatArray(channelCount)
        frameOutput = FloatArray(channelCount)
        applied = null
        appliedFilters = null
        dsp.configure(sampleRate, channelCount)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return

        val output = replaceOutputBuffer(inputBuffer.remaining()).order(ByteOrder.nativeOrder())
        inputBuffer.order(ByteOrder.nativeOrder())
        refreshConfiguration()
        val channels = channelCount
        if (channels <= 0) {
            output.put(inputBuffer)
            output.flip()
            return
        }
        val frameBytes = channels * if (encoding == C.ENCODING_PCM_FLOAT) Float.SIZE_BYTES else Short.SIZE_BYTES
        val frames = if (frameBytes > 0) inputBuffer.remaining() / frameBytes else 0
        // AUReverb2 couples the stereo pair, so the deck is processed frame by frame.
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> {
                while (inputBuffer.remaining() >= Float.SIZE_BYTES * channels) {
                    for (channel in 0 until channels) frameInput[channel] = inputBuffer.float
                    dsp.processFrame(frameInput, frameOutput)
                    for (channel in 0 until channels) output.putFloat(frameOutput[channel])
                }
            }
            C.ENCODING_PCM_16BIT -> {
                while (inputBuffer.remaining() >= Short.SIZE_BYTES * channels) {
                    for (channel in 0 until channels) {
                        frameInput[channel] = inputBuffer.short / Short.MAX_VALUE.toFloat()
                    }
                    dsp.processFrame(frameInput, frameOutput)
                    for (channel in 0 until channels) {
                        output.putShort((frameOutput[channel].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort())
                    }
                }
            }
        }
        while (inputBuffer.hasRemaining() && output.hasRemaining()) output.put(inputBuffer.get())
        output.flip()
        if (frames > 0) {
            processedFrames += frames
            val offset = streamContentOffsetUs
            if (offset != C.TIME_UNSET && sampleRate > 0) {
                state.publishWrittenContent(offset + processedFrames * 1_000_000L / sampleRate)
            }
        }
    }

    override fun onFlush() {
        dsp.flush()
    }

    /**
     * Media3 flushes the processor chain at every stream (re)start and hands us the presentation
     * time of the next buffer as [AudioProcessor.StreamMetadata.positionOffsetUs] - the content
     * position this stream starts at (a seek target, the incoming start of a transition, 0 at the
     * top of a track). Counting frames from there gives the exact write cursor.
     */
    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        streamContentOffsetUs = streamMetadata.positionOffsetUs
        processedFrames = 0L
        state.publishWrittenContent(C.TIME_UNSET)
        onFlush()
    }

    override fun onReset() {
        sampleRate = 0
        channelCount = 0
        encoding = C.ENCODING_INVALID
        applied = null
        appliedFilters = null
        frameInput = FloatArray(2)
        frameOutput = FloatArray(2)
        streamContentOffsetUs = C.TIME_UNSET
        processedFrames = 0L
        state.publishWrittenContent(C.TIME_UNSET)
        dsp.flush()
    }

    private fun refreshConfiguration() {
        val settings = state.snapshot()
        if (settings != applied) {
            applied = settings
            dsp.apply(settings)
        }
        val filters = filterState?.snapshot()
        if (filters != appliedFilters) {
            appliedFilters = filters
            // A missing filter state keeps all four filters on their bypass defaults.
            dsp.applyFilters(filters ?: AutoMixFilterSettings())
        }
    }
}

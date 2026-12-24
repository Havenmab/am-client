package com.ljyh.mei.playback

import dev.amautomix.automix.render.DualLaneMixPoint
import dev.amautomix.automix.scheduler.LaneTrack
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * The frame-aligned signals one analysed window carries, at the 50 frames per second the model runs at.
 *
 * Times are absolute track seconds. A time outside the window reads the fallback, so a scorer never
 * mistakes "not analysed" for "silent".
 */
class AutoMixWindowSignals(
    val regionStartMs: Long,
    val energy: FloatArray,
    val loudnessDb: FloatArray,
    val low: FloatArray,
    val mid: FloatArray,
    val high: FloatArray,
    val novelty: FloatArray,
) {
    fun energyAt(seconds: Double): Float = valueAt(energy, seconds, 0f)

    fun loudnessAt(seconds: Double): Float = valueAt(loudnessDb, seconds, -120f)

    fun noveltyAt(seconds: Double): Float = valueAt(novelty, seconds, 0f)

    fun profileAt(seconds: Double) = AutoMixSpectralProfile(
        low = valueAt(low, seconds, 0f),
        mid = valueAt(mid, seconds, 0f),
        high = valueAt(high, seconds, 0f),
    )

    private fun valueAt(values: FloatArray, seconds: Double, fallback: Float): Float {
        val frame = ((seconds - regionStartMs / 1_000.0) * FRAMES_PER_SECOND).roundToInt()
        return if (frame in values.indices) values[frame] else fallback
    }

    private companion object {
        const val FRAMES_PER_SECOND = 50.0
    }
}

data class AutoMixSpectralProfile(val low: Float, val mid: Float, val high: Float)

data class BeatNetTrackAnalysis(
    val bpm: Double,
    val confidence: Double,
    val beatsMs: LongArray,
    val downbeatsMs: LongArray,
    /** The window's signals; null when the analysis carries beats only. */
    val signals: AutoMixWindowSignals? = null,
    /** True when the beats came from the provider's own analysis instead of the local model. */
    val fromProvider: Boolean = false,
)

data class BeatNetPairAnalysis(val outgoing: BeatNetTrackAnalysis, val incoming: BeatNetTrackAnalysis)

data class SmartAutoMixPlan(
    val outgoingStartMs: Long,
    val incomingStartMs: Long,
    /** Transition duration: wall-clock target schedule duration when admitted, else outgoing song span. */
    val durationMs: Long,
    /**
     * The incoming lane's own song-time region length (incomingEnd - incomingStart), 0 when the
     * plan has no separate incoming region (legacy planner / fallback). The style automation is
     * anchored in each lane's song-time region (TahoeDsp27 evaluates its ramps at song seconds),
     * so the incoming lane's envelope must be sampled at its own content progress instead of the
     * outgoing's transition duration when the two region spans differ.
     */
    val incomingSpanMs: Long = 0L,
    val outgoingEndRate: Float,
    val incomingStartRate: Float,
    val confidence: Double,
    /**
     * The iOS 27.2.1 style that planned this pair; null when the MeloX planner produced it. The A1
     * fallback candidate carries the non-beat-matched catalog style whose gain ramps it matches
     * (1 constant-power cross-fade, 0 Gapless).
     */
    val styleId: Int? = null,
    val styleName: String? = null,
    /**
     * The two-lane gain automation (see autoMixStyleGainsAt): the chosen style's envelope, or the
     * A1 fallback/dead-air ramps when the beat-matched families declined.
     */
    val styleGains: AutoMixStyleGains? = null,
    /** The style's LOW_PASS / HI_PASS automation, when it has one (see autoMixFilterAt). */
    val styleFilters: AutoMixStyleFilters? = null,
    /** The style's ts_rate ramp window in transition progress (0..1); a full ramp by default. */
    val rateRampStart: Float = 0f,
    val rateRampEnd: Float = 1f,
    /** The style's SEND_MIXER / AUX_DELAY chain, when that lane uses a delay (see autoMixEffectAt). */
    val styleEffects: AutoMixStyleEffects? = null,
    /**
     * Native per-lane rate schedule (target alignedBeatSchedule27 step table when admitted, else
     * the RateSchedule 0.5 s fallback). When present the controller samples it at each deck's
     * content position; null keeps the progress-driven linear ramp above (legacy planner plans /
     * styles without ts_rate).
     */
    val outgoingRateLane: AutoMixRateLane? = null,
    val incomingRateLane: AutoMixRateLane? = null,
    /**
     * The outgoing lane's own song-time region length. 0 keeps the old behavior of using
     * [durationMs] (legacy/fallback plans). For a target alignedBeatSchedule27 transition,
     * [durationMs] is the wall-clock transition duration while this remains the song span used
     * for style gain/filter progress.
     */
    val outgoingSpanMs: Long = 0L,
)

/**
 * One song-time step of the native rate schedule (RateSchedule.packSteps / playbackRate).
 * [transitionStartSec]/[transitionEndSec] are filled for steps taken from target
 * alignedBeatSchedule27 (wall-clock transition seconds); NaN on the legacy 0.5 s rate-lane
 * fallback, where progress keeps using the linear ramp formula.
 */
data class AutoMixRateStep(
    val songStartSec: Double,
    val songEndSec: Double,
    val rate: Float,
    val transitionStartSec: Double = Double.NaN,
    val transitionEndSec: Double = Double.NaN,
)

/**
 * One lane of the native rate schedule: the resolved style ramp window in song time
 * (startRate before [songStartSec], endRate after [songEndSec], linear between) plus its step
 * table. Target CORE27 lanes carry alignedBeatSchedule27 steps (0.2 s preferred boundaries and
 * transition bounds); the CORE26/fallback lane uses the 0.5 s RateSchedule grid.
 */
data class AutoMixRateLane(
    val songStartSec: Double,
    val songEndSec: Double,
    val startRate: Double,
    val endRate: Double,
    val steps: List<AutoMixRateStep> = emptyList(),
) {
    /** The continuous ramp law (RateRamp.rateAt, curve tag 128 = linear). */
    fun rateAt(songSec: Double): Float {
        val value = if (!(songEndSec > songStartSec)) {
            if (songSec >= songEndSec) endRate else startRate
        } else when {
            songSec <= songStartSec -> startRate
            songSec >= songEndSec -> endRate
            else -> startRate + (endRate - startRate) * (songSec - songStartSec) / (songEndSec - songStartSec)
        }
        return value.toFloat()
    }
}

/**
 * The chosen style's two-lane gain envelope in transition-relative seconds. [usesOutgoing] /
 * [usesIncoming] say whether that lane actually carried an out_gain ramp in the style: lanes without
 * one keep the controller's crossfade curve instead of a made-up default.
 */
data class AutoMixStyleGains(
    val points: List<DualLaneMixPoint>,
    val usesOutgoing: Boolean,
    val usesIncoming: Boolean,
)

/**
 * Samples the style gain envelope at [progress] (0..1) and falls back per lane to the controller's
 * own crossfade gains when the style has no ramp for that lane.
 */
/** One lane's filter automation from the chosen style; times are transition-relative seconds. */
data class AutoMixLaneFilter(
    val lowPassHz: LaneTrack? = null,
    val lowPassResonance: LaneTrack? = null,
    val highPassHz: LaneTrack? = null,
    /** hp_reso: the dB resonance of the main high-pass (TahoeDsp27.resonanceQ). */
    val highPassResonance: LaneTrack? = null,
    /** REMIX_FX filter A/B: on (0..1), type (0 = low-pass, 1 = high-pass), cutoff (Hz), resonance (0..1). */
    val remixFilterAOn: LaneTrack? = null,
    val remixFilterAType: LaneTrack? = null,
    val remixFilterACutoff: LaneTrack? = null,
    val remixFilterAResonance: LaneTrack? = null,
    val remixFilterBOn: LaneTrack? = null,
    val remixFilterBType: LaneTrack? = null,
    val remixFilterBCutoff: LaneTrack? = null,
    val remixFilterBResonance: LaneTrack? = null,
) {
    val isEmpty: Boolean
        get() = lowPassHz == null && lowPassResonance == null && highPassHz == null &&
            highPassResonance == null &&
            remixFilterAOn == null && remixFilterAType == null && remixFilterACutoff == null &&
            remixFilterAResonance == null && remixFilterBOn == null && remixFilterBType == null &&
            remixFilterBCutoff == null && remixFilterBResonance == null
}

/** Both lanes' filter automation for one transition. */
data class AutoMixStyleFilters(
    val durationSeconds: Double,
    val outgoing: AutoMixLaneFilter,
    val incoming: AutoMixLaneFilter,
)

/**
 * Samples a lane's filter tracks at [progress] (0..1); null when the style leaves that lane's
 * filters alone (the deck keeps its bypassed DSPGraph defaults).
 */
internal fun autoMixFilterAt(
    progress: Float,
    filters: AutoMixStyleFilters,
    lane: AutoMixLaneFilter,
): AutoMixFilterSettings? {
    if (lane.isEmpty) return null
    val t = progress.coerceIn(0f, 1f) * filters.durationSeconds
    fun value(track: LaneTrack?, fallback: Float): Float = track?.valueAt(t)?.toFloat() ?: fallback
    fun remixCutoff(on: LaneTrack?, cutoff: LaneTrack?): Float {
        if (on != null && value(on, 0f) < 0.5f) return 0f
        return value(cutoff, 0f)
    }
    return AutoMixFilterSettings(
        lowPassHz = value(lane.lowPassHz, AutoMixFilterState.DEFAULT_LOW_PASS_HZ),
        lowPassResonance = value(lane.lowPassResonance, 0f),
        highPassHz = value(lane.highPassHz, AutoMixFilterState.DEFAULT_HIGH_PASS_HZ),
        highPassResonance = value(lane.highPassResonance, 0f),
        remixFilterAHz = remixCutoff(lane.remixFilterAOn, lane.remixFilterACutoff),
        remixFilterAType = value(lane.remixFilterAType, 0f).let { kotlin.math.round(it).toInt() }.coerceIn(0, 2),
        remixFilterAResonance = value(lane.remixFilterAResonance, 0f),
        remixFilterBHz = remixCutoff(lane.remixFilterBOn, lane.remixFilterBCutoff),
        remixFilterBType = value(lane.remixFilterBType, 0f).let { kotlin.math.round(it).toInt() }.coerceIn(0, 2),
        remixFilterBResonance = value(lane.remixFilterBResonance, 0f),
        // Target TahoeDsp27 hasHp/hasLp = hasInstruction("HI_PASS"/"LOW_PASS"): a lane track
        // exists for every catalog filter instruction, so the track presence is the target flag.
        lowPassEnabled = lane.lowPassHz != null,
        highPassEnabled = lane.highPassHz != null,
    )
}

/**
 * One lane's send/delay automation from the chosen style; times are transition-relative seconds.
 * Tracks the style does not mention stay null and take the DSPGraph defaults.
 */
data class AutoMixLaneEffect(
    val dryGain: LaneTrack? = null,
    val wetGain: LaneTrack? = null,
    val sendGain: LaneTrack? = null,
    val delayDryWet: LaneTrack? = null,
    val delayTime: LaneTrack? = null,
    val delayFeedback: LaneTrack? = null,
    val delayLowPassHz: LaneTrack? = null,
    /** REMIX_FX reverb: on (0..1), send, dry, wet, decay seconds. */
    val reverbOn: LaneTrack? = null,
    val reverbSend: LaneTrack? = null,
    val reverbDry: LaneTrack? = null,
    val reverbWet: LaneTrack? = null,
    val reverbTime: LaneTrack? = null,
    /** REMIX_FX flanger: on (0..1), LFO Hz, depth/center/mix (0..1), feedback (0..1). */
    val flangerOn: LaneTrack? = null,
    val flangerRate: LaneTrack? = null,
    val flangerDepth: LaneTrack? = null,
    val flangerFeedback: LaneTrack? = null,
    val flangerCenter: LaneTrack? = null,
    val flangerMix: LaneTrack? = null,
    /** REMIX_FX gater: on, rate (Hz), depth (0..1). */
    val gaterOn: LaneTrack? = null,
    val gaterRate: LaneTrack? = null,
    val gaterDepth: LaneTrack? = null,
    /** remixfx_gater_noise_level / _cutoff (0..1 each; Java evaluates missing ones as 0.5). */
    val gaterNoiseLevel: LaneTrack? = null,
    val gaterNoiseCutoff: LaneTrack? = null,
    /** REMIX_FX repeater: on, rate (1..5), mix (0..1); beatsPerMinute resolves the loop length. */
    val repeaterOn: LaneTrack? = null,
    val repeaterRate: LaneTrack? = null,
    val repeaterMix: LaneTrack? = null,
    val beatsPerMinute: LaneTrack? = null,
    /**
     * REMIX_FX TapeDelay (remixfx_delay_on / _rate / _feedback / _level): after the flanger and
     * before the remix reverb. No 27.2.1 style currently carries these parameters.
     */
    val tapeDelayOn: LaneTrack? = null,
    val tapeDelayRate: LaneTrack? = null,
    val tapeDelayFeedback: LaneTrack? = null,
    val tapeDelayLevel: LaneTrack? = null,
    /**
     * AUFilter peak EQ (FILTER instruction): Fcf1 centre Hz, Fcg1 gain dB, Fbw1 bandwidth octaves.
     * No 27.2.1 style currently carries them; the app's TenBandEqualizerProcessor is a user EQ,
     * not this lane node.
     */
    val peakEqHz: LaneTrack? = null,
    val peakEqGainDb: LaneTrack? = null,
    val peakEqBandwidthOctaves: LaneTrack? = null,
    /** INPUT_GAIN player_gain: the lane input gain (Gain1, before AURemixFX). */
    val playerGain: LaneTrack? = null,
    /** remixfx_lfo_phase_sync: while > 0.5 the gater and flanger LFOs restart on the rising edge. */
    val lfoPhaseSync: LaneTrack? = null,
    /** AUX_REVERB in the wet branch: dry/wet (0..100 in the style) and decay seconds. */
    val auxReverbDryWet: LaneTrack? = null,
    /** fx_reverb_low_frequency_decay_time (RVlf). */
    val auxReverbSeconds: LaneTrack? = null,
    /** fx_reverb_high_frequency_decay_time (RVhf). */
    val auxReverbHighDecaySeconds: LaneTrack? = null,
    /** fx_reverb_min_delay_time / fx_reverb_max_delay_time (RVmi / RVma). */
    val auxReverbMinDelaySeconds: LaneTrack? = null,
    val auxReverbMaxDelaySeconds: LaneTrack? = null,
    /** fx_reverb_randomize_reflections (RVrr). */
    val auxReverbRandomize: LaneTrack? = null,
    /** fx_reverb_gain (RVga, dB). */
    val auxReverbGainDb: LaneTrack? = null,
    /**
     * Target TahoeDsp27 L111 hasRemixFx: true when this lane carries the REMIX_FX instruction.
     * Null when unknown (direct LaneEffect fixtures), in which case the DSP infers it from the
     * mapped remix dots. The bridge sets true/false from the LaneProgram instruction names, so
     * an incoming REMIX_FX lane with only bpm/filters stays a non-empty REMIX lane.
     */
    val remixFx: Boolean? = null,
) {
    val isEmpty: Boolean
        get() = dryGain == null && wetGain == null && sendGain == null && delayDryWet == null &&
            delayTime == null && delayFeedback == null && delayLowPassHz == null &&
            reverbOn == null && reverbSend == null && reverbDry == null && reverbWet == null &&
            reverbTime == null && flangerOn == null && flangerRate == null && flangerDepth == null &&
            flangerFeedback == null && flangerCenter == null && flangerMix == null &&
            gaterOn == null && gaterRate == null && gaterDepth == null && gaterNoiseLevel == null && gaterNoiseCutoff == null && repeaterOn == null &&
            repeaterRate == null && repeaterMix == null && beatsPerMinute == null &&
            tapeDelayOn == null && tapeDelayRate == null && tapeDelayFeedback == null &&
            tapeDelayLevel == null &&
            peakEqHz == null && peakEqGainDb == null && peakEqBandwidthOctaves == null &&
            playerGain == null && lfoPhaseSync == null &&
            auxReverbDryWet == null && auxReverbSeconds == null &&
            auxReverbHighDecaySeconds == null && auxReverbMinDelaySeconds == null &&
            auxReverbMaxDelaySeconds == null && auxReverbRandomize == null &&
            auxReverbGainDb == null && remixFx != true

    /** The dry/wet percentages in the style JSON (0..100) are scaled to 0..1 here. */
    val hasDelay: Boolean get() = delayDryWet != null || delayTime != null || delayFeedback != null

    val hasReverb: Boolean get() = reverbOn != null || reverbSend != null || reverbWet != null

    /**
     * Target TahoeDsp27 hasWetBranch = hasAuxDelay || hasAuxReverb || hasParam("fx_mixer_wet"):
     * any AUX_DELAY / AUX_REVERB parameter or the fx_mixer_wet track opens the wet branch even
     * while its current gain is 0.
     */
    val hasWetBranch: Boolean
        get() = wetGain != null || delayDryWet != null || delayTime != null ||
            delayFeedback != null || delayLowPassHz != null ||
            auxReverbDryWet != null || auxReverbSeconds != null ||
            auxReverbHighDecaySeconds != null || auxReverbMinDelaySeconds != null ||
            auxReverbMaxDelaySeconds != null || auxReverbRandomize != null ||
            auxReverbGainDb != null
}

/** Both lanes' send/delay automation for one transition. */
data class AutoMixStyleEffects(
    val durationSeconds: Double,
    val outgoing: AutoMixLaneEffect,
    val incoming: AutoMixLaneEffect,
)

/**
 * Samples a lane's send/delay chain at [progress] (0..1); null when the style leaves the lane's
 * dry/wet chain alone (the DSPGraph defaults apply: full dry, muted wet).
 */
internal fun autoMixEffectAt(
    progress: Float,
    effects: AutoMixStyleEffects,
    lane: AutoMixLaneEffect,
): AutoMixEffectSettings? {
    if (lane.isEmpty) return null
    val t = progress.coerceIn(0f, 1f) * effects.durationSeconds
    fun value(track: LaneTrack?, fallback: Float): Float = track?.valueAt(t)?.toFloat() ?: fallback
    // TahoeDsp27.clamp(v, lo, hi): non-finite falls back to lo; max(lo, min(hi, v)) so a lower
    // bound above hi (aux maxDelay = minDelay + .001 > 1) still yields the lower bound, like Java.
    fun clampTarget(v: Float, lo: Float, hi: Float): Float =
        if (!v.isFinite()) lo else maxOf(lo, minOf(hi, v))
    // AUReverb2 needs maximumDelay > minimumDelay; the engine's ranges overlap at 0.0001..1.
    val auxMinDelay = clampTarget(value(lane.auxReverbMinDelaySeconds, 0.008f), 0.0001f, 1f)
    // TahoeDsp27 L360: clamp(raw, minDelay + 0.001, 1.0) (non-finite -> the lower bound).
    val auxMaxDelay = clampTarget(
        value(lane.auxReverbMaxDelaySeconds, 0.05f), auxMinDelay + 0.001f, 1f
    )
    return AutoMixEffectSettings(
        dryGain = value(lane.dryGain, 1f),
        wetGain = value(lane.wetGain, 0f),
        sendGain = value(lane.sendGain, 1f),
        // Every fallback below is the 27.2.1 DSPGraph default (DSPGraph.dspg) / TahoeDsp27 eval
        // fallback, not zero: DLdw 0, DLdt 1, DLfb 50, DLlf 2500, RXvw 1, RXvt 1, RXfr 1, RXfm 1,
        // RXff 0, RXfd 0, RXfc 0, RXgr 1, RXgd 1, RXpr 1, RXpm 1, RVdw 0, RVlf 1, RVhf .5, RVmi
        // .008, RVma .05, RVga 0. The clamp ranges follow TahoeDsp27.processSubBlock: AUX delay
        // (L351-356) target 0.01..2.2 s, feedback 0..0.92, LP 100..sr*0.45 (sr clamp applied in the
        // DSP); RXvt 0.2..20 (L328), RXff/RXfd/RXfc -0.85..0.85/0..1/0..1, RVlf/RVhf 0.1..20
        // (L363-364), RVmi/RVma 0.0001..1 (L359-360), RVga -24..24 (L366). RVrr
        // (fx_reverb_randomize_reflections) is NOT clamped: target L361 treats it as the boolean
        // threshold >= 0.5 with a fixed seed 1, not as a seed/index.
        delayDryWet = clampTarget(value(lane.delayDryWet, 0f) / 100f, 0f, 1f),
        delaySeconds = clampTarget(value(lane.delayTime, 1f), 0.01f, 2.2f),
        delayFeedback = clampTarget(value(lane.delayFeedback, 50f) / 100f, 0f, 0.92f),
        delayLowPassHz = clampTarget(value(lane.delayLowPassHz, 2500f), 100f, 22050f),
        reverbOn = value(lane.reverbOn, 0f) >= 0.5f,
        reverbSend = clampTarget(value(lane.reverbSend, 0f), 0f, 1f),
        reverbDry = clampTarget(value(lane.reverbDry, 1f), 0f, 1f),
        reverbWet = clampTarget(value(lane.reverbWet, 1f), 0f, 1f),
        reverbSeconds = clampTarget(value(lane.reverbTime, 1f), 0.2f, 20f),
        flangerOn = value(lane.flangerOn, 0f) >= 0.5f,
        flangerRate = clampTarget(value(lane.flangerRate, 1f), 0f, 15f),
        flangerDepth = clampTarget(value(lane.flangerDepth, 0f), 0f, 1f),
        flangerFeedback = clampTarget(value(lane.flangerFeedback, 0f), -0.85f, 0.85f),
        flangerCenter = clampTarget(value(lane.flangerCenter, 0f), 0f, 1f),
        flangerMix = clampTarget(value(lane.flangerMix, 1f), 0f, 1f),
        gaterOn = value(lane.gaterOn, 0f) >= 0.5f,
        gaterRateHz = clampTarget(value(lane.gaterRate, 1f), 0f, 15f),
        gaterDepth = clampTarget(value(lane.gaterDepth, 1f), 0f, 1f),
        // TahoeDsp27 eval fallback for the two noise parameters is 0.5 when the style omits them.
        gaterNoiseLevel = clampTarget(value(lane.gaterNoiseLevel, 0.5f), 0f, 1f),
        gaterNoiseCutoff = clampTarget(value(lane.gaterNoiseCutoff, 0.5f), 0f, 1f),
        repeaterOn = value(lane.repeaterOn, 0f) >= 0.5f,
        repeaterRate = clampTarget(value(lane.repeaterRate, 1f), 0f, 7f),
        repeaterMix = clampTarget(value(lane.repeaterMix, 1f), 0f, 1f),
        // TahoeDsp27 L282: remixfx_beats_per_minute clamps 30..260, shared by gater/flanger/repeater.
        beatsPerMinute = clampTarget(value(lane.beatsPerMinute, 120f), 30f, 260f),
        // TahoeDsp27 L322-325: on >= 0.5, rate 0..23, feedback 0..0.90, level 0..1.
        tapeDelayOn = value(lane.tapeDelayOn, 0f) >= 0.5f,
        tapeDelayRate = clampTarget(value(lane.tapeDelayRate, 10f), 0f, 23f),
        tapeDelayFeedback = clampTarget(value(lane.tapeDelayFeedback, 0f), 0f, 0.90f),
        tapeDelayLevel = clampTarget(value(lane.tapeDelayLevel, 0f), 0f, 1f),
        // TahoeDsp27 L239-244: Fcf1 2500 Hz, Fcg1 0 dB, Fbw1 2 octaves when the style omits them.
        peakEqHz = value(lane.peakEqHz, 2500f),
        peakEqGainDb = value(lane.peakEqGainDb, 0f),
        peakEqBandwidthOctaves = value(lane.peakEqBandwidthOctaves, 2f),
        auxReverbDryWet = clampTarget(value(lane.auxReverbDryWet, 0f) / 100f, 0f, 1f),
        auxReverbSeconds = clampTarget(value(lane.auxReverbSeconds, 1f), 0.1f, 20f),
        auxReverbHighDecay = clampTarget(value(lane.auxReverbHighDecaySeconds, 0.5f), 0.1f, 20f),
        auxReverbMinDelay = auxMinDelay,
        auxReverbMaxDelay = auxMaxDelay,
        // TahoeDsp27 L361: raw eval, mapped to the boolean randomize threshold in AutoMixEffects.
        auxReverbRandomize = value(lane.auxReverbRandomize, 1f),
        // TahoeDsp27 L366: clamp(-24, 24), default 0.0 dB (not 1).
        auxReverbGainDb = clampTarget(value(lane.auxReverbGainDb, 0f), -24f, 24f),
        inputGain = value(lane.playerGain, 1f).coerceIn(0f, 1f),
        lfoPhaseSync = value(lane.lfoPhaseSync, 0f) >= 0.5f,
        wetBranchEnabled = lane.hasWetBranch,
        remixFxEnabled = lane.remixFx,
    )
}

/**
 * One lane's own progress through its style region, from its deck's content position. The style
 * automation is authored relative to the lane's song-time region (TahoeDsp27 samples its ramps at
 * song seconds), so the outgoing lane runs over [outgoingStart, outgoingEnd] and the incoming over
 * [incomingStart, incomingEnd]. With equal spans this is the transition progress; a zero span
 * (legacy planner or a fallback without a separate incoming region) keeps [fallbackProgress].
 */
internal fun autoMixLaneProgress(
    positionMs: Long,
    startMs: Long,
    spanMs: Long,
    fallbackProgress: Float,
): Float {
    if (spanMs <= 0L) return fallbackProgress.coerceIn(0f, 1f)
    return ((positionMs - startMs).toFloat() / spanMs.toFloat()).coerceIn(0f, 1f)
}

internal fun autoMixStyleGainsAt(
    progress: Float,
    baseOutgoing: Float,
    baseIncoming: Float,
    gains: AutoMixStyleGains?,
): Pair<Float, Float> = autoMixStyleGainsAt(progress, progress, baseOutgoing, baseIncoming, gains)

/**
 * Samples the style's two-lane gain envelope with one progress per lane: the outgoing lane at
 * [outgoingProgress], the incoming lane at [incomingProgress]. A lane whose song-time region is
 * shorter than the outgoing region (e.g. styles 16/20, where the incoming region is trimmed to its
 * beat span) then reaches its final gain earlier, as it does natively, instead of being stretched
 * to the outgoing's transition duration.
 */
internal fun autoMixStyleGainsAt(
    outgoingProgress: Float,
    incomingProgress: Float,
    baseOutgoing: Float,
    baseIncoming: Float,
    gains: AutoMixStyleGains?,
): Pair<Float, Float> {
    if (gains == null || gains.points.size < 2) return baseOutgoing to baseIncoming
    val first = gains.points.first()
    val last = gains.points.last()
    val span = last.timeSec - first.timeSec
    fun sample(progress: Float): Pair<Double, Double> {
        val t = first.timeSec + progress.coerceIn(0f, 1f) * span
        var right = 1
        while (right < gains.points.size - 1 && gains.points[right].timeSec < t) right++
        val r = gains.points[right]
        val l = gains.points[right - 1]
        val fraction = if (r.timeSec > l.timeSec) {
            ((t - l.timeSec) / (r.timeSec - l.timeSec)).coerceIn(0.0, 1.0)
        } else {
            1.0
        }
        return (l.outgoingGain + (r.outgoingGain - l.outgoingGain) * fraction) to
            (l.incomingGain + (r.incomingGain - l.incomingGain) * fraction)
    }
    val outgoing = if (gains.usesOutgoing) {
        sample(outgoingProgress).first.toFloat().coerceIn(0f, 1f)
    } else {
        baseOutgoing
    }
    val incoming = if (gains.usesIncoming) {
        sample(incomingProgress).second.toFloat().coerceIn(0f, 1f)
    } else {
        baseIncoming
    }
    return outgoing to incoming
}

/** What a track pair falls back to when no smart plan can be made. */
enum class AutoMixFallbackBehavior { Crossfade, ShortCrossfade, Normal }

/** The user settings a smart plan is made with. */
internal data class AutoMixTransitionOptions(
    val transitionBars: Int,
    val tailCutBars: Int,
    val tempoMatching: Boolean,
    val maximumTempoAdjustmentPercent: Float,
    val skipsQuietOpening: Boolean,
    val minimumAnalysisConfidence: Float,
)

/**
 * Chooses where two tracks overlap, ported from MeloX's AutoMix planner.
 *
 * The duration is fixed first from the bar counts, then every pair of beat-aligned start points is
 * scored and the lowest penalty wins. The port keeps MeloX's weights and thresholds; the only difference
 * is that the outgoing side is analysed as one window at the end of the track, so its candidates start
 * at that window.
 */
internal object AutoMixTransitionPlanner {
    private data class TempoRates(val alignedIncomingBpm: Double, val outgoingEnd: Double, val incomingStart: Double)

    fun plan(
        options: AutoMixTransitionOptions,
        outgoingDurationMs: Long,
        incomingDurationMs: Long,
        pair: BeatNetPairAnalysis,
    ): SmartAutoMixPlan? {
        val outgoing = pair.outgoing
        val incoming = pair.incoming
        val confidence = min(outgoing.confidence, incoming.confidence)
        val outgoingSignals = outgoing.signals ?: return null
        val incomingSignals = incoming.signals ?: return null
        if (confidence < options.minimumAnalysisConfidence) return null
        if (!outgoing.bpm.isFinite() || !incoming.bpm.isFinite() || outgoing.bpm <= 0 || incoming.bpm <= 0) return null
        if (outgoing.beatsMs.isEmpty() || incoming.beatsMs.isEmpty()) return null

        val outgoingDuration = outgoingDurationMs / 1_000.0
        val incomingDuration = incomingDurationMs / 1_000.0
        if (outgoingDuration <= 1 || incomingDuration <= 1) return null

        val rates = tempoRates(outgoing.bpm, incoming.bpm, options)
        val outgoingSecondsPerBeat = 60 / outgoing.bpm
        val incomingSecondsPerBeat = 60 / rates.alignedIncomingBpm
        val secondsPerBar = outgoingSecondsPerBeat * 4
        val desiredOutgoingEnd = min(max(outgoingDuration - options.tailCutBars * secondsPerBar, 1.0), outgoingDuration)
        val requestedDuration = options.transitionBars * 4 * (outgoingSecondsPerBeat + incomingSecondsPerBeat) / 2
        val averageOutgoingRate = (1 + rates.outgoingEnd) / 2
        val averageIncomingRate = (rates.incomingStart + 1) / 2
        val maximumDuration = min(
            min(
                max((desiredOutgoingEnd - 0.5) / max(averageOutgoingRate, 0.01), 0.0),
                max((incomingDuration - 0.5) / max(averageIncomingRate, 0.01), 0.0),
            ),
            32.0,
        )
        val transitionDuration = min(max(requestedDuration, 3.0), maximumDuration)
        if (transitionDuration < 1) return null

        val candidate = AutoMixTransitionScorer.bestCandidate(
            outgoing = outgoing,
            incoming = incoming,
            outgoingDuration = outgoingDuration,
            incomingDuration = incomingDuration,
            desiredOutgoingEnd = desiredOutgoingEnd,
            transitionDuration = transitionDuration,
            outgoingEndRate = rates.outgoingEnd,
            incomingStartRate = rates.incomingStart,
            skipsQuietOpening = options.skipsQuietOpening,
        ) ?: return null

        return SmartAutoMixPlan(
            outgoingStartMs = (candidate.outgoingStartTime * 1_000).roundToLong(),
            incomingStartMs = (candidate.incomingStartTime * 1_000).roundToLong(),
            durationMs = (transitionDuration * 1_000).roundToLong(),
            outgoingEndRate = rates.outgoingEnd.toFloat(),
            incomingStartRate = rates.incomingStart.toFloat(),
            confidence = confidence,
        )
    }

    private fun tempoRates(outgoingBpm: Double, incomingBpm: Double, options: AutoMixTransitionOptions): TempoRates {
        val nearest = listOf(incomingBpm / 2, incomingBpm, incomingBpm * 2)
            .minByOrNull { abs(it - outgoingBpm) } ?: incomingBpm
        if (!options.tempoMatching) return TempoRates(nearest, 1.0, 1.0)
        // The percentage is a ceiling, not a cut-off: the incoming track starts no further from its own
        // tempo than that, and the outgoing one ends at exactly the tempo the incoming starts at, so the
        // two stay matched for the whole overlap.
        val limit = (options.maximumTempoAdjustmentPercent / 100.0).coerceIn(0.0, MAXIMUM_TEMPO_ADJUSTMENT)
        if (limit <= 0.0) return TempoRates(nearest, 1.0, 1.0)
        val incomingStart = (outgoingBpm / nearest).coerceIn(1 - limit, 1 + limit)
        val aligned = outgoingBpm / incomingStart
        return TempoRates(alignedIncomingBpm = aligned, outgoingEnd = incomingStart, incomingStart = incomingStart)
    }

    /** The widest tempo change a transition may make, whatever the setting asks for. */
    private const val MAXIMUM_TEMPO_ADJUSTMENT = 0.08
}

internal data class AutoMixTransitionCandidate(
    val outgoingStartTime: Double,
    val incomingStartTime: Double,
    val score: Double,
)

/** Scores every pair of beat-aligned start points and keeps the lowest penalty. */
internal object AutoMixTransitionScorer {
    fun bestCandidate(
        outgoing: BeatNetTrackAnalysis,
        incoming: BeatNetTrackAnalysis,
        outgoingDuration: Double,
        incomingDuration: Double,
        desiredOutgoingEnd: Double,
        transitionDuration: Double,
        outgoingEndRate: Double,
        incomingStartRate: Double,
        skipsQuietOpening: Boolean,
    ): AutoMixTransitionCandidate? {
        val outgoingSignals = outgoing.signals ?: return null
        val incomingSignals = incoming.signals ?: return null
        val outgoingContentDuration = tempoContentSeconds(transitionDuration, 1.0, outgoingEndRate)
        val incomingContentDuration = tempoContentSeconds(transitionDuration, incomingStartRate, 1.0)
        val latestOutgoingStart = desiredOutgoingEnd - outgoingContentDuration
        // The signals cover one window, so a start whose overlap would run past it is not considered;
        // MeloX analyses the whole track and has no such limit.
        val incomingWindowEnd = incomingSignals.regionStartMs / 1_000.0 + incomingSignals.energy.size / 50.0
        val latestIncomingStart = min(
            min(min(incomingDuration * 0.25, 48.0), incomingDuration - incomingContentDuration - 0.25),
            max(incomingWindowEnd - incomingContentDuration, 0.0),
        )
        if (latestOutgoingStart <= 0 || latestIncomingStart < 0) return null

        val outgoingBeats = AutoMixSignalMetrics.beatCandidates(outgoing)
        val incomingBeats = AutoMixSignalMetrics.beatCandidates(incoming)
        if (outgoingBeats.isEmpty() || incomingBeats.isEmpty()) return null

        val targetOutgoingStart = latestOutgoingStart
        val earliestOutgoingStart = max(
            max(outgoingDuration * 0.52, targetOutgoingStart - max(transitionDuration * 2, 24.0)),
            outgoingSignals.regionStartMs / 1_000.0,
        )
        var outgoingCandidates = outgoingBeats.filter {
            it.time >= earliestOutgoingStart && it.time <= latestOutgoingStart + 0.08
        }
        if (outgoingCandidates.isEmpty()) {
            outgoingCandidates = outgoingBeats.filter { it.time <= latestOutgoingStart + 0.08 }.takeLast(48)
        }
        var incomingCandidates = incomingBeats.filter { it.time >= 0 && it.time <= latestIncomingStart + 0.08 }
        if (incomingCandidates.isEmpty()) incomingCandidates = listOf(AutoMixBeatCandidate(0.0, 0))
        if (outgoingCandidates.isEmpty() || incomingCandidates.isEmpty()) return null

        var best: AutoMixTransitionCandidate? = null
        for (outgoingCandidate in outgoingCandidates) {
            for (incomingCandidate in incomingCandidates) {
                val score = score(
                    outgoingCandidate, incomingCandidate, targetOutgoingStart, transitionDuration,
                    outgoingEndRate, incomingStartRate, outgoingSignals, incomingSignals, skipsQuietOpening,
                )
                val current = best
                if (current != null && score >= current.score) continue
                best = AutoMixTransitionCandidate(outgoingCandidate.time, incomingCandidate.time, score)
            }
        }
        return best
    }

    private fun score(
        outgoingCandidate: AutoMixBeatCandidate,
        incomingCandidate: AutoMixBeatCandidate,
        targetOutgoingStart: Double,
        transitionDuration: Double,
        outgoingEndRate: Double,
        incomingStartRate: Double,
        outgoing: AutoMixWindowSignals,
        incoming: AutoMixWindowSignals,
        skipsQuietOpening: Boolean,
    ): Double {
        val timingPenalty = min(
            abs(outgoingCandidate.time - targetOutgoingStart) / max(transitionDuration * 1.75, 12.0),
            1.0,
        )
        val phrasePenalty = (
            AutoMixSignalMetrics.phrasePenalty(outgoingCandidate.index) +
                AutoMixSignalMetrics.phrasePenalty(incomingCandidate.index)
            ) / 2
        val boundaryPenalty = 1 - (
            AutoMixSignalMetrics.boundaryStrength(outgoingCandidate.time, outgoing) +
                AutoMixSignalMetrics.boundaryStrength(incomingCandidate.time, incoming)
            ) / 2
        val contourPenalty = (
            AutoMixSignalMetrics.outgoingContourPenalty(outgoingCandidate.time, outgoing) +
                AutoMixSignalMetrics.incomingContourPenalty(incomingCandidate.time, incoming)
            ) / 2
        val quietIncomingPenalty = if (skipsQuietOpening) {
            max(0.2 - AutoMixSignalMetrics.meanEnergy(incomingCandidate.time, 1.5, incoming), 0.0) / 0.2
        } else {
            0.0
        }
        val quietOutgoingPenalty = max(0.12 - AutoMixSignalMetrics.meanEnergy(outgoingCandidate.time, 1.5, outgoing), 0.0) / 0.12
        val overlapPenalty = AutoMixTransitionOverlapScorer.penalty(
            outgoingStart = outgoingCandidate.time,
            incomingStart = incomingCandidate.time,
            transitionDuration = transitionDuration,
            outgoingEndRate = outgoingEndRate,
            incomingStartRate = incomingStartRate,
            outgoing = outgoing,
            incoming = incoming,
        )
        val tempoPenalty = min(abs(incomingStartRate - 1) / 0.08, 1.0)
        return timingPenalty * 0.25 +
            phrasePenalty * 0.08 +
            boundaryPenalty * 0.19 +
            contourPenalty * 0.13 +
            quietIncomingPenalty * 0.09 +
            quietOutgoingPenalty * 0.05 +
            overlapPenalty * 0.17 +
            tempoPenalty * 0.04
    }
}

/** Penalises the overlap itself: how the two tracks' loudness and spectra collide while both play. */
internal object AutoMixTransitionOverlapScorer {
    private const val SAMPLE_COUNT = 16

    fun penalty(
        outgoingStart: Double,
        incomingStart: Double,
        transitionDuration: Double,
        outgoingEndRate: Double,
        incomingStartRate: Double,
        outgoing: AutoMixWindowSignals,
        incoming: AutoMixWindowSignals,
    ): Double {
        var continuityPenalty = 0.0
        var lowFrequencyCrowding = 0.0
        var midFrequencyCrowding = 0.0
        var spectralMismatch = 0.0
        var loudnessMismatch = 0.0
        val outgoingReference = AutoMixSignalMetrics.meanEnergy(outgoingStart, 1.0, outgoing)
        val incomingEndTime = incomingStart + tempoContentSeconds(transitionDuration, incomingStartRate, 1.0)
        val incomingReference = AutoMixSignalMetrics.meanEnergy(max(incomingEndTime - 1, incomingStart), 1.0, incoming)

        for (sampleIndex in 0..SAMPLE_COUNT) {
            val progress = sampleIndex.toDouble() / SAMPLE_COUNT
            val outgoingTime = outgoingStart + tempoContentSeconds(transitionDuration, 1.0, outgoingEndRate, progress)
            val incomingTime = incomingStart + tempoContentSeconds(transitionDuration, incomingStartRate, 1.0, progress)
            val (outgoingGain, incomingGain) = equalPowerGains(progress)
            val outgoingEnergy = outgoing.energyAt(outgoingTime).toDouble()
            val incomingEnergy = incoming.energyAt(incomingTime).toDouble()
            val combinedEnergy = outgoingEnergy * outgoingGain + incomingEnergy * incomingGain
            val expectedEnergy = outgoingReference + (incomingReference - outgoingReference) * progress
            continuityPenalty += min(abs(combinedEnergy - expectedEnergy), 1.0)

            val outgoingProfile = outgoing.profileAt(outgoingTime)
            val incomingProfile = incoming.profileAt(incomingTime)
            val overlapGain = min(outgoingGain, incomingGain)
            lowFrequencyCrowding += min(
                outgoingProfile.low * outgoingGain,
                incomingProfile.low * incomingGain,
            )
            val outgoingMidPresence = max(outgoingProfile.mid - 0.3, 0.0) * outgoingEnergy
            val incomingMidPresence = max(incomingProfile.mid - 0.3, 0.0) * incomingEnergy
            midFrequencyCrowding += min(outgoingMidPresence * outgoingGain, incomingMidPresence * incomingGain)
            spectralMismatch += spectralDifference(outgoingProfile, incomingProfile) * overlapGain
            loudnessMismatch += loudnessDifference(outgoing, outgoingTime, incoming, incomingTime) * overlapGain
        }

        val divisor = (SAMPLE_COUNT + 1).toDouble()
        return min(
            continuityPenalty / divisor * 0.36 +
                lowFrequencyCrowding / divisor * 0.22 +
                midFrequencyCrowding / divisor * 0.17 +
                spectralMismatch / divisor * 0.1 +
                loudnessMismatch / divisor * 0.15,
            1.0,
        )
    }

    private fun spectralDifference(outgoing: AutoMixSpectralProfile, incoming: AutoMixSpectralProfile): Double =
        abs(outgoing.low - incoming.low).toDouble() +
            abs(outgoing.mid - incoming.mid).toDouble() +
            abs(outgoing.high - incoming.high).toDouble()

    private fun loudnessDifference(
        outgoing: AutoMixWindowSignals,
        outgoingTime: Double,
        incoming: AutoMixWindowSignals,
        incomingTime: Double,
    ): Double {
        val outgoingLoudness = outgoing.loudnessAt(outgoingTime).toDouble()
        val incomingLoudness = incoming.loudnessAt(incomingTime).toDouble()
        if (!outgoingLoudness.isFinite() || !incomingLoudness.isFinite()) return 0.0
        return min(abs(outgoingLoudness - incomingLoudness) / 18, 1.0)
    }
}

internal data class AutoMixBeatCandidate(val time: Double, val index: Int)

/** The per-frame measurements the scorer reads. */
internal object AutoMixSignalMetrics {
    fun boundaryStrength(time: Double, signals: AutoMixWindowSignals): Double {
        val novelty = (-8..8).maxOf { signals.noveltyAt(max(time + it * 0.1, 0.0)).toDouble() }
        val before = meanEnergy(max(time - 1.5, 0.0), 1.5, signals)
        val after = meanEnergy(time, 1.5, signals)
        return min(novelty * 0.75 + abs(after - before) * 0.25, 1.0)
    }

    fun outgoingContourPenalty(time: Double, signals: AutoMixWindowSignals): Double {
        val before = meanEnergy(max(time - 2, 0.0), 2.0, signals)
        val after = meanEnergy(time, 2.0, signals)
        return min(max(after - before, 0.0), 1.0)
    }

    fun incomingContourPenalty(time: Double, signals: AutoMixWindowSignals): Double {
        val opening = meanEnergy(time, 1.5, signals)
        val following = meanEnergy(time + 2, 1.5, signals)
        return min(max(opening - following, 0.0), 1.0)
    }

    /** Zero on a 16-beat boundary, one halfway between two of them. */
    fun phrasePenalty(beatIndex: Int): Double {
        val remainder = beatIndex % 16
        return min(remainder, 16 - remainder) / 8.0
    }

    fun meanEnergy(from: Double, duration: Double, signals: AutoMixWindowSignals): Double {
        val sampleCount = max((duration / 0.1).roundToInt(), 1)
        var total = 0.0
        for (index in 0..sampleCount) {
            total += signals.energyAt(from + index * duration / sampleCount)
        }
        return total / (sampleCount + 1)
    }

    /** Beats and downbeats as one ordered boundary list, without a boundary closer than 80 ms to the last. */
    fun beatCandidates(analysis: BeatNetTrackAnalysis): List<AutoMixBeatCandidate> {
        val sorted = (analysis.beatsMs + analysis.downbeatsMs).map { it / 1_000.0 }.sorted()
        val boundaries = ArrayList<Double>(sorted.size)
        for (time in sorted) {
            val previous = boundaries.lastOrNull()
            if (previous != null && abs(time - previous) < 0.08) continue
            boundaries += time
        }
        return boundaries.mapIndexed { index, time -> AutoMixBeatCandidate(time, index) }
    }
}

/** Seconds of content a wall-clock [duration] covers while the rate moves from [startRate] to [endRate]. */
internal fun tempoContentSeconds(duration: Double, startRate: Double, endRate: Double, through: Double = 1.0): Double =
    duration * (startRate * through + (endRate - startRate) * (through.pow(3) - through.pow(4) / 2))

/** The equal-power gains at [progress]: the curve the overlap scorer evaluates with. */
internal fun equalPowerGains(progress: Double): Pair<Double, Double> {
    val clamped = progress.coerceIn(0.0, 1.0)
    val smoothed = clamped * clamped * (3 - 2 * clamped)
    return cos(smoothed * PI / 2) to sin(smoothed * PI / 2)
}
